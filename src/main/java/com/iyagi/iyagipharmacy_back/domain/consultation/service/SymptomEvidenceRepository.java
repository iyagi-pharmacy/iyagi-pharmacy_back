package com.iyagi.iyagipharmacy_back.domain.consultation.service;

import com.iyagi.iyagipharmacy_back.domain.consultation.dto.ConsultationCard;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class SymptomEvidenceRepository {
    private final JdbcTemplate jdbc;

    SymptomEvidenceRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    record Document(String name, String content, String sourceName, String sourceUrl) {}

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
