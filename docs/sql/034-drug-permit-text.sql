-- 일부 품목의 허가 원문은 utf8mb4 기준으로 TEXT의 65,535바이트를 초과한다.
ALTER TABLE drug_products
    MODIFY COLUMN name VARCHAR(768) NOT NULL,
    MODIFY COLUMN indications MEDIUMTEXT NULL,
    MODIFY COLUMN directions MEDIUMTEXT NULL,
    MODIFY COLUMN precautions MEDIUMTEXT NULL;
