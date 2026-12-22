-- 최초 1회 적용. 성분 갱신 시마다 별도 캐시 경로를 사용하고 수집 재개 시에만 같은 경로를 쓴다.
-- python3 scripts/import-drug-catalog.py --jar <jar> --cache <새 경로> --ingredients-only
-- amount는 basis 기준의 공식 분량이다. 단위 환산이나 정제 총중량을 이용한 추정은 하지 않는다.
CREATE TABLE drug_product_ingredients (
    id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    product_id BIGINT UNSIGNED NOT NULL,
    ingredient_code VARCHAR(64) NOT NULL,
    ingredient_name VARCHAR(512) NOT NULL,
    amount DECIMAL(36,16),
    unit VARCHAR(120),
    basis TEXT,
    source_url VARCHAR(2048) NOT NULL,
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    CONSTRAINT uq_product_ingredient UNIQUE (product_id, ingredient_code),
    CONSTRAINT fk_ingredient_product FOREIGN KEY (product_id) REFERENCES drug_products(id),
    CONSTRAINT chk_ingredient_amount CHECK (
        (amount IS NULL AND unit IS NULL AND basis IS NULL)
        OR (amount IS NOT NULL AND amount > 0 AND unit IS NOT NULL AND basis IS NOT NULL)
    )
);
