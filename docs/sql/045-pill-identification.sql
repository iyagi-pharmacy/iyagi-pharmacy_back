-- #45 기존 품목 테이블에 한 번 적용한다. 상담 사진 테이블과 별개다.
-- imprint_front, imprint_back, pill_image_url은 기존 컬럼을 사용한다.
ALTER TABLE drug_products ADD COLUMN pill_shape VARCHAR(120);
ALTER TABLE drug_products ADD COLUMN pill_color1 VARCHAR(120);
ALTER TABLE drug_products ADD COLUMN pill_color2 VARCHAR(120);
ALTER TABLE drug_products ADD COLUMN line_front VARCHAR(120);
ALTER TABLE drug_products ADD COLUMN line_back VARCHAR(120);
-- 최신 낱알 자료와 연결된 품목만 식별에 사용한다.
ALTER TABLE drug_products ADD COLUMN pill_identified BOOLEAN NOT NULL DEFAULT FALSE;

CREATE INDEX ix_pill_front ON drug_products (imprint_front, pill_shape);
CREATE INDEX ix_pill_back ON drug_products (imprint_back, pill_shape);
CREATE INDEX ix_pill_shape ON drug_products (pill_shape, pill_color1);
