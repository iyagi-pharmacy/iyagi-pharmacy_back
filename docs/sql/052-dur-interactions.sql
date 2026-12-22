-- --import-drugs --dur <자료 기준일 YYYY-MM-DD> <병용금기 전체 응답 JSON 디렉터리>
-- 검색 조건 없이 같은 페이지 크기로 수집한 원본 응답을 페이지별로 저장한다.
-- READY 상태이고 두 품목 모두 이번 적재 범위에 있을 때만 규칙 부재를 해석한다.
CREATE TABLE dur_sync (
    id INT PRIMARY KEY CHECK (id = 1),
    status VARCHAR(16) NOT NULL CHECK (status IN ('EMPTY','LOADING','READY','FAILED')),
    attempt BIGINT NOT NULL DEFAULT 0,
    data_as_of DATE,
    source_name VARCHAR(128) NOT NULL,
    source_url VARCHAR(512) NOT NULL,
    CHECK (status <> 'READY' OR data_as_of IS NOT NULL)
);

INSERT INTO dur_sync (id, status, source_name, source_url)
VALUES (1, 'EMPTY', '식약처 DUR 품목정보', 'https://www.data.go.kr/data/15059486/openapi.do');

CREATE TABLE dur_products (
    product_id BIGINT UNSIGNED PRIMARY KEY,
    sync_id INT NOT NULL DEFAULT 1,
    FOREIGN KEY (sync_id) REFERENCES dur_sync(id),
    FOREIGN KEY (product_id) REFERENCES drug_products(id)
);

-- 기본 스키마의 dur_interactions를 확장한다. 기존 행이 있다면 원본 자료와 먼저 대조한다.
ALTER TABLE dur_interactions ADD COLUMN dur_seq_low VARCHAR(64) NOT NULL;
ALTER TABLE dur_interactions ADD COLUMN dur_seq_high VARCHAR(64) NOT NULL;
ALTER TABLE dur_interactions ADD CONSTRAINT chk_dur_order CHECK (first_drug_id < second_drug_id);
ALTER TABLE dur_interactions ADD CONSTRAINT uq_dur_rule
    UNIQUE (first_drug_id, second_drug_id, rule_code, dur_seq_low, dur_seq_high);
-- 식약처 금기내용이 누락된 규칙은 유지하고 판정 시 UNDETERMINED로 구분한다.
ALTER TABLE dur_interactions MODIFY COLUMN reason TEXT NULL;
