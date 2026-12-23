package com.iyagi.iyagipharmacy_back.domain.consultation.service;

import com.iyagi.iyagipharmacy_back.domain.consultation.dto.ConsultationCard;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class SymptomEvidenceRepository {
    private final JdbcTemplate jdbc;

    SymptomEvidenceRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    record Document(String name, String content, String sourceName, String sourceUrl) {}

    Map<Long, Document> photoEffects(List<Long> ids) {
        var effects = new HashMap<Long, Document>();
        if (ids.isEmpty()) return effects;
        new NamedParameterJdbcTemplate(jdbc).query("""
                SELECT product_id, product_name, content, source_name, source_url
                FROM drug_evidence_documents
                WHERE product_id IN (:ids) AND field_name = 'effects' AND content IS NOT NULL
                """, Map.of("ids", ids), rs -> {
            effects.putIfAbsent(rs.getLong("product_id"), new Document(rs.getString("product_name"),
                    rs.getString("content"), rs.getString("source_name"), rs.getString("source_url")));
        });
        return effects;
    }

    Optional<Document> findDocument(long productId, String field) {
        return findDocument(productId, field, true);
    }

    // 증상 추천은 일반약으로 한정한다. 사진에서 사용자가 선택한 품목은 전문약도 공식 원문을 조회한다.
    Optional<Document> findSelectedDocument(long productId, String field) {
        return findDocument(productId, field, false);
    }

    private Optional<Document> findDocument(long productId, String field, boolean otcOnly) {
        return jdbc.query("""
                SELECT product_name, content, source_name, source_url
                FROM drug_evidence_documents
                WHERE product_id = ? AND field_name = ? AND (? = FALSE OR is_otc = 1)
                """, (rs, row) -> new Document(rs.getString("product_name"), rs.getString("content"),
                rs.getString("source_name"), rs.getString("source_url")), productId, field, otcOnly).stream().findFirst();
    }

    record Component(String code, BigDecimal amount, String unit, String basis) {}
    record Formula(String form, List<Component> components) {}

    // 성분 전체의 공식 분량과 기준량, 제형이 모두 확인될 때만 같은 조성으로 묶는다.
    Map<Long, Formula> formulas(List<Long> ids) {
        if (ids.isEmpty()) return Map.of();
        Map<Long, Formula> result = new HashMap<>();
        new NamedParameterJdbcTemplate(jdbc).query("""
                SELECT p.id, p.dosage_form, i.ingredient_code, i.amount, i.unit, i.basis
                FROM drug_products p JOIN drug_product_ingredients i ON i.product_id = p.id
                WHERE p.id IN (:ids) AND NULLIF(TRIM(p.dosage_form), '') IS NOT NULL
                ORDER BY p.id, i.ingredient_code
                """, Map.of("ids", ids), rs -> {
            long id = rs.getLong("id");
            String form = rs.getString("dosage_form").strip();
            result.computeIfAbsent(id, key -> new Formula(form, new ArrayList<>())).components()
                    .add(new Component(rs.getString("ingredient_code"), rs.getBigDecimal("amount"),
                            rs.getString("unit"), rs.getString("basis")));
        });
        result.values().removeIf(formula -> formula.components().stream().anyMatch(component ->
                component.amount() == null || component.unit() == null || component.unit().isBlank()
                        || component.basis() == null || component.basis().isBlank()));
        return result;
    }

    List<ConsultationCard> findCandidates(String terms) {
        // 주의사항에만 증상이 등장한 품목이 추천되지 않도록 효능 원문 색인만 검색한다.
        // 동점은 PK 순서로 정렬해 같은 근거 집합의 순서가 바뀌지 않게 한다.
        return jdbc.query("""
                SELECT p.id AS product_id, p.name AS product_name, p.indications AS content,
                       '식품의약품안전처 의약품안전나라' AS source_name, p.source_url,
                       p.precautions, p.directions, p.adverse_effects
                FROM drug_products p
                WHERE TRIM(p.category) IN ('일반의약품', '[일반의약품]', 'OTC')
                  AND p.source_url LIKE 'https://nedrug.mfds.go.kr/pbp/CCBBB01/getItemDetail?itemSeq=%'
                  AND MATCH(p.indications) AGAINST (? IN NATURAL LANGUAGE MODE)
                ORDER BY MATCH(p.indications) AGAINST (? IN NATURAL LANGUAGE MODE) DESC, p.id
                LIMIT 15
                """, (rs, row) -> new ConsultationCard(rs.getLong("product_id"), rs.getString("product_name"),
                rs.getString("content"), rs.getString("source_name"), rs.getString("source_url"),
                rs.getString("precautions"), rs.getString("directions"), rs.getString("adverse_effects")),
                terms, terms);
    }
}
