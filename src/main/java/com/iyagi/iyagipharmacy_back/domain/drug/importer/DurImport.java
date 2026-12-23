package com.iyagi.iyagipharmacy_back.domain.drug.importer;

import java.io.File;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

final class DurImport {
    private DurImport() {}

    private record Rule(long low, long high, String code, String lowSeq, String highSeq) {}

    static int importPages(DataSource db, LocalDate date, File directory) {
        var jdbc = new JdbcTemplate(db);
        var tx = new TransactionTemplate(new DataSourceTransactionManager(db));
        // 적재 트랜잭션이 롤백되거나 프로세스가 종료돼도 이전 자료를 최신으로 오인하지 않는다.
        long attempt = tx.execute(status -> {
            // 과거 자료는 적재 시도 전에 거부해 최신 자료의 조회 상태와 시도 번호를 보존한다.
            if (jdbc.update("""
                    UPDATE dur_sync SET attempt=attempt+1, status='LOADING'
                    WHERE id=1 AND (data_as_of IS NULL OR data_as_of<=?)
                    """, date) != 1) {
                throw new IllegalArgumentException("현재 DUR 자료보다 이전 기준일의 자료는 적재할 수 없습니다.");
            }
            return jdbc.queryForObject("SELECT attempt FROM dur_sync WHERE id=1", Long.class);
        });
        try {
            Map<String, Long> products = new HashMap<>();
            jdbc.query("SELECT item_code, id FROM drug_products", rs -> {
                products.put(rs.getString(1), rs.getLong(2));
            });
            var rules = readPages(directory, products);
            tx.executeWithoutResult(status -> {
                if (jdbc.update("""
                        UPDATE dur_sync SET status='READY', data_as_of=?
                        WHERE id=1 AND attempt=? AND (data_as_of IS NULL OR data_as_of<=?)
                        """, date, attempt, date) != 1) {
                    throw new IllegalArgumentException("더 최근의 DUR 자료 또는 적재 시도가 있습니다.");
                }
                jdbc.update("DELETE FROM dur_interactions");
                jdbc.update("DELETE FROM dur_products");
                jdbc.batchUpdate("INSERT INTO dur_products(product_id) VALUES (?)", products.values(),
                        500, (ps, id) -> ps.setLong(1, id));
                jdbc.batchUpdate("""
                        INSERT INTO dur_interactions
                        (first_drug_id, second_drug_id, rule_code, dur_seq_low, dur_seq_high, reason, source_url)
                        VALUES (?, ?, ?, ?, ?, ?, (SELECT source_url FROM dur_sync WHERE id=1))
                        """, rules.entrySet(), 500, (ps, entry) -> {
                    Rule rule = entry.getKey();
                    ps.setLong(1, rule.low());
                    ps.setLong(2, rule.high());
                    ps.setString(3, rule.code());
                    ps.setString(4, rule.lowSeq());
                    ps.setString(5, rule.highSeq());
                    ps.setString(6, entry.getValue().isEmpty() ? null : entry.getValue());
                });
            });
            return rules.size();
        } catch (RuntimeException failure) {
            jdbc.update("UPDATE dur_sync SET status='FAILED' WHERE id=1 AND attempt=?", attempt);
            throw failure;
        }
    }

    private static Map<Rule, String> readPages(File directory, Map<String, Long> products) {
        File[] files = directory.listFiles(file -> file.isFile() && file.getName().endsWith(".json"));
        if (files == null || files.length == 0) {
            throw new IllegalArgumentException("DUR 응답 파일이 없습니다.");
        }
        var mapper = new JsonMapper();
        Map<Rule, String> rules = new HashMap<>();
        Set<Integer> pages = new HashSet<>();
        Set<String> missingCodes = new HashSet<>();
        int total = 0;
        int size = 0;
        for (File file : files) {
            JsonNode root = mapper.readTree(file);
            if (!"00".equals(root.path("header").path("resultCode").asText())) {
                throw new IllegalArgumentException(file.getName() + " 식약처 응답 오류");
            }
            JsonNode body = root.path("body");
            int page = Integer.parseInt(required(body, "pageNo"));
            int count = Integer.parseInt(required(body, "totalCount"));
            int limit = Integer.parseInt(required(body, "numOfRows"));
            if (pages.isEmpty()) {
                total = count;
                size = limit;
            }
            if (total <= 0 || size <= 0 || count != total || limit != size || page < 1
                    || page > files.length || !pages.add(page) || Math.ceilDiv(total, size) != files.length) {
                throw new IllegalArgumentException(file.getName() + " DUR 페이지 누락 또는 중복");
            }
            JsonNode items = body.path("items");
            if (items.isObject() && items.has("item")) {
                items = items.path("item");
                if (items.isObject()) items = mapper.createArrayNode().add(items);
            }
            if (!items.isArray() || items.size() != Math.min(size, total - (page - 1) * size)) {
                throw new IllegalArgumentException(file.getName() + " DUR 응답 건수 불일치");
            }
            for (JsonNode item : items) {
                addRule(item.has("item") ? item.path("item") : item, products, rules, missingCodes);
            }
        }
        if (!missingCodes.isEmpty()) {
            System.out.printf("DUR 원본 중 로컬 품목과 연결되지 않은 품목기준코드 %d개 (예시 %s)%n",
                    missingCodes.size(), missingCodes.stream().sorted().limit(5).toList());
        }
        if (rules.isEmpty()) throw new IllegalArgumentException("연결 가능한 병용금기 규칙이 없습니다.");
        return rules;
    }

    private static void addRule(JsonNode row, Map<String, Long> products, Map<Rule, String> rules, Set<String> missingCodes) {
        if (!"병용금기".equals(required(row, "TYPE_NAME"))) {
            throw new IllegalArgumentException("병용금기 자료를 확인하세요.");
        }
        String firstCode = required(row, "ITEM_SEQ");
        String secondCode = required(row, "MIXTURE_ITEM_SEQ");
        Long first = products.get(firstCode);
        Long second = products.get(secondCode);
        if (first == null) missingCodes.add(firstCode);
        if (second == null) missingCodes.add(secondCode);
        if (first == null || second == null || first.equals(second)) return;

        String code = required(row, "TYPE_CODE");
        String a = required(row, "DUR_SEQ");
        String b = required(row, "MIXTURE_DUR_SEQ");
        Rule key = first < second ? new Rule(first, second, code, a, b) : new Rule(second, first, code, b, a);
        // 원본에서 금기내용이 비어 있어도 해당 조합의 규칙 자체를 누락시키지 않는다.
        JsonNode content = row.path("PROHBT_CONTENT");
        if (!content.isString() && !content.isNull()) {
            throw new IllegalArgumentException("DUR 필드 오류 PROHBT_CONTENT");
        }
        String reason = content.isNull() ? "" : content.asText().strip();
        String previous = rules.putIfAbsent(key, reason);
        if (previous != null && !previous.equals(reason)) {
            throw new IllegalArgumentException("동일 DUR 규칙의 금기내용이 다릅니다. " + key);
        }
    }

    private static String required(JsonNode row, String field) {
        JsonNode value = row.path(field);
        if ((!value.isString() && !value.isIntegralNumber()) || value.asText().isBlank()) {
            throw new IllegalArgumentException("DUR 필드 오류 " + field);
        }
        return value.asText().strip();
    }
}
