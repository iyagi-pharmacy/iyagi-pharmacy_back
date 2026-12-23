-- 복용약 사진 기능을 배포하기 전에 백엔드가 사용하는 iyagi DB에 한 번 적용한다.
-- 사진이 없는 기존 복용약과 신규 복용약은 NULL을 사용한다.
USE iyagi;

ALTER TABLE user_medications
    ADD COLUMN image_storage_key VARCHAR(512) NULL;

SHOW COLUMNS FROM user_medications LIKE 'image_storage_key';
