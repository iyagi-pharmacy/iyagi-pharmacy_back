-- #34 적재 테이블에 한 번 적용한다. 기존 통합 주의사항에서 상호작용을 추측하지 않고,
-- e약은요 원본을 재적재할 때부터 전용 필드를 채운다.
ALTER TABLE drug_products ADD COLUMN interactions MEDIUMTEXT NULL;

-- 한국어 검색을 위해 MySQL의 ngram 파서를 사용한다. 증상 검색은 효능 색인만,
-- 항목별 검색은 해당 열의 MATCH ... AGAINST를 사용해 근거 항목을 구분할 수 있다.
CREATE FULLTEXT INDEX ft_drug_indications ON drug_products (indications) WITH PARSER ngram;
CREATE FULLTEXT INDEX ft_drug_directions ON drug_products (directions) WITH PARSER ngram;
CREATE FULLTEXT INDEX ft_drug_precautions ON drug_products (precautions) WITH PARSER ngram;
CREATE FULLTEXT INDEX ft_drug_adverse_effects ON drug_products (adverse_effects) WITH PARSER ngram;
CREATE FULLTEXT INDEX ft_drug_interactions ON drug_products (interactions) WITH PARSER ngram;

-- 품목 PK와 항목명으로 문서를 식별한다. 원본에서 직접 읽으므로 재적재·수정·삭제 시
-- 문서 복제본을 동기화할 필요가 없다. 출처는 상세 API와 같은 식약처 품목 페이지다.
CREATE OR REPLACE VIEW drug_evidence_documents AS
SELECT CONCAT(p.id, '-', f.field_name) AS document_id, p.id AS product_id,
       p.name AS product_name, p.category,
       CASE WHEN TRIM(p.category) IN ('일반의약품', '[일반의약품]', 'OTC') THEN 1 ELSE 0 END AS is_otc,
       f.field_name,
       CASE f.field_name
           WHEN 'effects' THEN p.indications
           WHEN 'directions' THEN p.directions
           WHEN 'precautions' THEN p.precautions
           WHEN 'adverseEffects' THEN p.adverse_effects
           WHEN 'interactions' THEN p.interactions
       END AS content,
       '식품의약품안전처 의약품안전나라' AS source_name, p.source_url
FROM drug_products p
CROSS JOIN (
    SELECT 'effects' AS field_name UNION ALL SELECT 'directions'
    UNION ALL SELECT 'precautions' UNION ALL SELECT 'adverseEffects' UNION ALL SELECT 'interactions'
) f
WHERE p.source_url LIKE 'https://nedrug.mfds.go.kr/pbp/CCBBB01/getItemDetail?itemSeq=%'
HAVING content IS NOT NULL AND REGEXP_LIKE(content, '[^[:space:]]');
