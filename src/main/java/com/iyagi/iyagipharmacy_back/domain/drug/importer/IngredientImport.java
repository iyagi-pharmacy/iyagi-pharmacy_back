package com.iyagi.iyagipharmacy_back.domain.drug.importer;

import static com.iyagi.iyagipharmacy_back.domain.drug.importer.DrugImportCommand.text;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

final class IngredientImport {
    private IngredientImport() {}

    record Summary(int products, int ingredients, int withAmount, int missingProduct, int missingComposition,
                   int interactions) {}
    private record Dose(BigDecimal amount, String unit, String basis) {}
    private record Ingredient(String code, String name, Dose dose) {}
    private static final Pattern ACTIVE = Pattern.compile("^\\[([A-Za-z0-9]{1,64})](.+)$");
    private static final Pattern NUMBER = Pattern.compile("[0-9]{1,20}(?:\\.[0-9]{1,16})?");
    private static final Set<String> UNKNOWN_UNITS = Set.of("", ".", "-", "적량", "분류되지 않는 함량단위");
    private static final Dose UNKNOWN = new Dose(null, null, null);

    private static List<Ingredient> parse(JsonNode row) {
        String main = text(row, "MAIN_ITEM_INGR");
        if (main == null) return List.of();

        // 주성분 코드와 이름만 신뢰한다. 첨가제(INGR_NAME)나 품목명에서 성분을 유추하지 않는다.
        var names = new LinkedHashMap<String, String>();
        var codes = new HashMap<String, String>();
        for (String part : main.split("\\|", -1)) {
            var match = ACTIVE.matcher(part.strip());
            if (!match.matches()) return List.of();
            String code = match.group(1);
            String name = match.group(2).strip();
            if (name.isBlank() || !name.equals(names.getOrDefault(code, name))
                    || !code.equals(codes.getOrDefault(name, code))) return List.of();
            names.put(code, name);
            codes.put(name, code);
        }

        // 성분 순서는 원료 목록과 다를 수 있다. 같은 이름에 기준량·분량이 여러 개면 함량을 확정하지 않는다.
        Map<String, Set<Dose>> doses = new HashMap<>();
        String material = text(row, "MATERIAL_NAME");
        if (material != null) {
            for (String part : material.split(";")) {
                var fields = new HashMap<String, String>();
                for (String pair : part.split("\\|")) {
                    int colon = pair.indexOf(':');
                    if (colon > 0) fields.put(pair.substring(0, colon).strip(), pair.substring(colon + 1).strip());
                }
                String name = fields.get("성분명");
                if (!codes.containsKey(name)) continue;
                String basis = fields.getOrDefault("총량", "");
                String unit = fields.getOrDefault("단위", "");
                String amount = fields.getOrDefault("분량", "");
                Dose dose = UNKNOWN;
                if (!basis.isBlank() && !basis.equals(".") && !basis.equals("-")
                        && !UNKNOWN_UNITS.contains(unit) && NUMBER.matcher(amount).matches()) {
                    var value = new BigDecimal(amount);
                    if (value.signum() > 0) dose = new Dose(value.stripTrailingZeros(), unit, basis);
                }
                doses.computeIfAbsent(name, key -> new HashSet<>()).add(dose);
            }
        }
        var ingredients = new ArrayList<Ingredient>();
        names.forEach((code, name) -> {
            var candidates = doses.getOrDefault(name, Set.of());
            ingredients.add(new Ingredient(code, name, candidates.size() == 1 ? candidates.iterator().next() : UNKNOWN));
        });
        return ingredients;
    }

    static Summary apply(DataSource db, Map<String, JsonNode> permits, Map<String, JsonNode> easy) {
        var jdbc = new JdbcTemplate(db);
        return new TransactionTemplate(new DataSourceTransactionManager(db)).execute(status -> {
            Map<String, Long> products = new HashMap<>();
            jdbc.query("SELECT item_code, id FROM drug_products", rs -> {
                products.put(rs.getString(1), rs.getLong(2));
            });
            var rows = new ArrayList<Object[]>();
            var keys = new HashMap<Long, Set<String>>();
            int missing = 0;
            int skipped = 0;
            int known = 0;
            for (var entry : permits.entrySet()) {
                String code = entry.getKey();
                Long id = products.get(code);
                if (id == null) {
                    missing++;
                    continue;
                }
                var ingredients = parse(entry.getValue());
                if (ingredients.isEmpty()) {
                    skipped++;
                    continue;
                }
                String source = DrugImportCommand.sourceUrl(code);
                for (var item : ingredients) {
                    keys.computeIfAbsent(id, key -> new HashSet<>()).add(item.code());
                    var dose = item.dose();
                    if (dose.amount() != null) known++;
                    rows.add(new Object[]{id, item.code(), item.name(), dose.amount(), dose.unit(), dose.basis(), source});
                }
            }
            if (rows.isEmpty()) throw new IllegalArgumentException("연결 가능한 주성분이 없습니다.");

            // 유효한 전체 성분 목록이 확인된 품목만 갱신한다. 기존 품목과 DUR 규칙은 변경하지 않는다.
            var removed = new ArrayList<Object[]>();
            jdbc.query("SELECT product_id, ingredient_code FROM drug_product_ingredients", rs -> {
                long product = rs.getLong(1);
                String code = rs.getString(2);
                if (keys.containsKey(product) && !keys.get(product).contains(code)) {
                    removed.add(new Object[]{product, code});
                }
            });
            batch(jdbc, "DELETE FROM drug_product_ingredients WHERE product_id=? AND ingredient_code=?", removed);
            batch(jdbc, """
                    INSERT INTO drug_product_ingredients
                        (product_id, ingredient_code, ingredient_name, amount, unit, basis, source_url)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    ON DUPLICATE KEY UPDATE ingredient_name=VALUES(ingredient_name), amount=VALUES(amount),
                        unit=VALUES(unit), basis=VALUES(basis), source_url=VALUES(source_url)
                    """, rows);

            // e약은요 상호작용 원문만 보완한다. 기존 주의사항·상호작용은 덮어쓰지 않는다.
            var updates = new ArrayList<Object[]>();
            easy.forEach((code, row) -> {
                String content = text(row, "intrcQesitm");
                if (content != null && products.containsKey(code)) updates.add(new Object[]{content, products.get(code)});
            });
            int filled = batch(jdbc, """
                    UPDATE drug_products SET interactions=? WHERE id=?
                    AND (interactions IS NULL OR TRIM(interactions)='')
                    """, updates);
            return new Summary(keys.size(), rows.size(), known, missing, skipped, filled);
        });
    }

    private static int batch(JdbcTemplate jdbc, String sql, List<Object[]> rows) {
        int count = 0;
        for (int i = 0; i < rows.size(); i += 500) {
            for (int n : jdbc.batchUpdate(sql, rows.subList(i, Math.min(i + 500, rows.size())))) {
                if (n > 0) count += n;
            }
        }
        return count;
    }
}
