package com.iyagi.iyagipharmacy_back.domain.consultation.service;

import com.iyagi.iyagipharmacy_back.domain.consultation.service.SymptomModel.Field;
import com.iyagi.iyagipharmacy_back.domain.drug.entity.DrugProduct;
import com.iyagi.iyagipharmacy_back.domain.drug.repository.DrugProductRepository;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
class InteractionEvidence {
    private static final Logger log = LoggerFactory.getLogger(InteractionEvidence.class);

    record Ingredient(String code, String name, BigDecimal amount, String unit, String basis, String sourceUrl) {}
    record Product(long productId, String name, String manufacturer, String sourceUrl,
                   List<Ingredient> ingredients, List<SymptomModel.Excerpt> excerpts) {}

    private final DrugProductRepository products;
    private final JdbcTemplate jdbc;

    InteractionEvidence(DrugProductRepository products, JdbcTemplate jdbc) {
        this.products = products;
        this.jdbc = jdbc;
    }

    List<Product> load(List<Long> ids) {
        // 상세 조회와 동일한 PK만 사용한다. 동명 품목이나 조회 순서로 두 약의 자료가 바뀌면 안 된다.
        Map<Long, DrugProduct> byId;
        try {
            byId = products.findAllById(ids).stream()
                    .collect(Collectors.toMap(DrugProduct::getId, Function.identity()));
        } catch (DataAccessException failure) {
            log.warn("병용 상담 품목 조회 실패 ({})", failure.getClass().getSimpleName());
            return List.of();
        }
        if (byId.size() != 2 || !byId.keySet().containsAll(ids)) return List.of();
        var ingredients = ingredients(ids);
        return ids.stream().map(id -> {
            var drug = byId.get(id);
            return new Product(id, drug.getName(), drug.getManufacturer(), drug.getSourceUrl(),
                    List.copyOf(ingredients.getOrDefault(id, List.of())), excerpts(drug));
        }).toList();
    }

    private Map<Long, List<Ingredient>> ingredients(List<Long> ids) {
        Map<Long, List<Ingredient>> grouped = new HashMap<>();
        try {
            jdbc.query("""
                    SELECT product_id, ingredient_code, ingredient_name, amount, unit, basis, source_url
                    FROM drug_product_ingredients WHERE product_id IN (?, ?)
                    ORDER BY product_id, ingredient_code
                    """, rs -> {
                // 함량이 불명확하면 분량·단위·기준량을 NULL 그대로 둔다. 품목명에서 추정하지 않는다.
                grouped.computeIfAbsent(rs.getLong("product_id"), key -> new ArrayList<>())
                        .add(new Ingredient(rs.getString("ingredient_code"), rs.getString("ingredient_name"),
                                rs.getBigDecimal("amount"), rs.getString("unit"), rs.getString("basis"),
                                rs.getString("source_url")));
            }, ids.getFirst(), ids.getLast());
            return grouped;
        } catch (DataAccessException failure) {
            // 성분 조회 장애가 있어도 이미 확인된 품목명과 공식 DUR 카드는 유지한다.
            log.warn("병용 상담 주성분 조회 실패 ({})", failure.getClass().getSimpleName());
            return Map.of();
        }
    }

    private static List<SymptomModel.Excerpt> excerpts(DrugProduct drug) {
        var summary = new DrugSummary();
        add(summary, drug, Field.effects, drug.getIndications());
        add(summary, drug, Field.directions, drug.getDirections());
        add(summary, drug, Field.precautions, drug.getPrecautions());
        add(summary, drug, Field.adverseEffects, drug.getAdverseEffects());
        add(summary, drug, Field.interactions, drug.getInteractions());
        var entries = new ArrayList<>(summary.excerpts());
        // 전용 상호작용 필드가 있어도 주의사항의 별도 절에 추가된 문단을 함께 검토한다.
        if (drug.getInteractions() != null && !drug.getInteractions().isBlank()
                && drug.getPrecautions() != null && drug.getSourceUrl() != null && !drug.getSourceUrl().isBlank()) {
            var embedded = new DrugSummary();
            embedded.add(Field.interactions, new SymptomEvidenceRepository.Document(drug.getName(),
                    drug.getPrecautions(), "식품의약품안전처 의약품안전나라", drug.getSourceUrl()), true);
            for (var item : embedded.excerpts()) {
                if (!item.text().matches(".*(병용|함께|같이|동시|투여 중|복용 중).*")) continue;
                if (entries.stream().noneMatch(e -> e.text().equals(item.text()))) {
                    entries.add(new SymptomModel.Excerpt(entries.size() + 1, Field.interactions, item.text()));
                }
            }
        }
        return List.copyOf(entries);
    }

    private static void add(DrugSummary summary, DrugProduct drug, Field field, String text) {
        // 전용 원문이 없는 항목은 주의사항의 명시적인 절로 대체한다.
        boolean embedded = text == null || text.isBlank();
        if (embedded && (field == Field.interactions || field == Field.adverseEffects)) {
            text = drug.getPrecautions();
        }
        if (text == null || text.isBlank() || drug.getSourceUrl() == null || drug.getSourceUrl().isBlank()) return;
        summary.add(field, new SymptomEvidenceRepository.Document(drug.getName(), text,
                "식품의약품안전처 의약품안전나라", drug.getSourceUrl()), embedded);
    }
}
