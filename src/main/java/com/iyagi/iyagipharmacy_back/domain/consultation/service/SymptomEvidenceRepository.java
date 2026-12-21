package com.iyagi.iyagipharmacy_back.domain.consultation.service;

import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class SymptomEvidenceRepository {
    private final JdbcTemplate jdbc;

    SymptomEvidenceRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // 기존 카드 필드(title, description, sourceName, sourceUrl)를 유지하며 상세 조회용 PK를 전달한다.
    record Card(long productId, String title, String description, String sourceName, String sourceUrl,
                String precautions, String directions, String adverseEffects) {}

    List<Card> findCandidates(String terms) {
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
                """, (rs, row) -> new Card(rs.getLong("product_id"), rs.getString("product_name"),
                rs.getString("content"), rs.getString("source_name"), rs.getString("source_url"),
                rs.getString("precautions"), rs.getString("directions"), rs.getString("adverse_effects")),
                terms, terms);
    }
}
