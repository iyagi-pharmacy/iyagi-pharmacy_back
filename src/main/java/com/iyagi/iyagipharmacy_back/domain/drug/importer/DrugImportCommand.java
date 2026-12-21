package com.iyagi.iyagipharmacy_back.domain.drug.importer;

import java.io.File;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 내려받은 식약처 JSON 두 파일을 한 트랜잭션으로 적재하는 명령이다. */
public final class DrugImportCommand {
    private DrugImportCommand() {}

    public static void run(String[] args) {
        if (args.length != 3) {
            throw new IllegalArgumentException("--import-drugs <e약은요.json> <품목허가상세.json>");
        }
        var db = new DriverManagerDataSource(System.getenv("DB_URL"), System.getenv("DB_USERNAME"),
                System.getenv("DB_PASSWORD"));
        var easy = readItems(new File(args[1]), "itemSeq");
        var permits = readItems(new File(args[2]), "ITEM_SEQ");
        int count = importItems(db, easy, permits);
        System.out.println("의약품 " + count + "개 적재 완료");
    }

    static Map<String, JsonNode> readItems(File file, String codeField) {
        JsonNode root = new JsonMapper().readTree(file);
        JsonNode items = root;
        if (!root.isArray()) {
            if (!"00".equals(root.path("header").path("resultCode").asText())) {
                throw new IllegalArgumentException(file.getName() + ": 식약처 응답 오류");
            }
            JsonNode body = root.path("body");
            items = body.path("items");
            if (!items.isArray() && body.path("totalCount").asInt(-1) == 0) {
                return Map.of();
            }
            if (items.isObject() && items.has("item")) {
                items = items.path("item");
                if (items.isObject()) {
                    items = new JsonMapper().createArrayNode().add(items);
                }
            }
        }
        if (!items.isArray()) {
            throw new IllegalArgumentException(file.getName() + ": 품목 배열을 확인하세요.");
        }
        var rows = new TreeMap<String, JsonNode>();
        for (JsonNode entry : items) {
            JsonNode row = entry.has("item") ? entry.path("item") : entry;
            String code = text(row, codeField);
            if (code == null || rows.putIfAbsent(code, row) != null) {
                throw new IllegalArgumentException(file.getName() + ": 품목 코드 누락 또는 중복 " + code);
            }
        }
        return rows;
    }

    static int importItems(javax.sql.DataSource db, Map<String, JsonNode> easy, Map<String, JsonNode> permits) {
        var codes = new java.util.TreeSet<>(easy.keySet());
        codes.addAll(permits.keySet());
        var jdbc = new NamedParameterJdbcTemplate(db);
        // 같은 순서로 잠금을 잡고, 중간에 한 행이라도 실패하면 두 파일의 변경을 함께 되돌린다.
        new TransactionTemplate(new DataSourceTransactionManager(db)).executeWithoutResult(status -> {
            for (String code : codes) {
                jdbc.update(UPSERT, parameters(code, easy.get(code), permits.get(code)));
            }
        });
        return codes.size();
    }

    private static MapSqlParameterSource parameters(String code, JsonNode easy, JsonNode permit) {
        String name = first(text(permit, "ITEM_NAME"), text(easy, "itemName"));
        if (name == null) {
            throw new IllegalArgumentException("품목명이 누락되었습니다. " + code);
        }
        // 의약품안전나라의 동일 품목 페이지에서 허가 정보와 e약은요를 함께 확인할 수 있다.
        String source = UriComponentsBuilder.fromUriString("https://nedrug.mfds.go.kr/pbp/CCBBB01/getItemDetail")
                .queryParam("itemSeq", "{code}").encode().buildAndExpand(code).toUriString();
        String warnings = Stream.of("atpnWarnQesitm", "atpnQesitm", "intrcQesitm")
                .map(field -> text(easy, field)).filter(java.util.Objects::nonNull)
                .collect(Collectors.joining("\n\n"));
        return new MapSqlParameterSource()
                .addValue("code", code).addValue("name", name).addValue("source", source)
                .addValue("category", text(permit, "ETC_OTC_CODE"))
                .addValue("manufacturer", first(text(permit, "ENTP_NAME"), text(easy, "entpName")))
                .addValue("indications", label(text(easy, "efcyQesitm"), permit, "EE_DOC_DATA"))
                .addValue("directions", label(text(easy, "useMethodQesitm"), permit, "UD_DOC_DATA"))
                .addValue("precautions", label(warnings.isEmpty() ? null : warnings, permit, "NB_DOC_DATA"))
                // 허가 자료만 갱신하면 상호작용을 보존하고, e약은요 경고가 갱신되면 삭제도 반영한다.
                .addValue("hasEasyRow", easy != null)
                .addValue("interactions", text(easy, "intrcQesitm"))
                .addValue("adverseEffects", text(easy, "seQesitm"))
                .addValue("image", text(easy, "itemImage"))
                .addValue("shelfLife", text(permit, "VALID_TERM"));
    }

    private static String label(String easy, JsonNode permit, String field) {
        return easy == null ? PermitLabel.read(text(permit, field)) : easy;
    }

    private static String text(JsonNode row, String field) {
        String value = row == null ? null : row.path(field).asText(null);
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static String first(String preferred, String fallback) {
        return preferred == null ? fallback : preferred;
    }

    // UNIQUE(item_code)가 충돌하면 기존 PK를 유지한다. 누락된 선택 항목은 기존 값을 보존한다.
    private static final String UPSERT = """
            INSERT INTO drug_products (item_code, name, category, manufacturer, indications,
                directions, precautions, interactions, adverse_effects, source_url, pill_image_url, shelf_life_text)
            VALUES (:code, :name, :category, :manufacturer, :indications, :directions,
                :precautions, :interactions, :adverseEffects, :source, :image, :shelfLife)
            ON DUPLICATE KEY UPDATE name = :name, source_url = :source,
                category = COALESCE(:category, category), manufacturer = COALESCE(:manufacturer, manufacturer),
                indications = COALESCE(:indications, indications), directions = COALESCE(:directions, directions),
                interactions = CASE WHEN :hasEasyRow AND :precautions IS NOT NULL THEN :interactions ELSE interactions END,
                precautions = COALESCE(:precautions, precautions), adverse_effects = COALESCE(:adverseEffects, adverse_effects),
                pill_image_url = COALESCE(:image, pill_image_url), shelf_life_text = COALESCE(:shelfLife, shelf_life_text)
            """;
}
