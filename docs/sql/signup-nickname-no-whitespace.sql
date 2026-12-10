-- MySQL 8의 iyagi에서 실행한다. 가입 요청을 중지하고, 조회 결과가 0인지 먼저 확인한다.
SELECT COUNT(*) AS invalid_nickname_groups
FROM (
    SELECT REGEXP_REPLACE(nickname, '[[:space:]]+', '') COLLATE utf8mb4_0900_bin AS normalized
    FROM users
    GROUP BY normalized
    HAVING normalized = '' OR COUNT(*) > 1
) AS invalid_nicknames;

-- 기존 닉네임의 공백을 지운 뒤 닉네임 컬럼 자체에 중복 제약을 건다.
UPDATE users SET nickname = REGEXP_REPLACE(nickname, '[[:space:]]+', '')
WHERE REGEXP_LIKE(nickname, '[[:space:]]');

-- 이미 비교 키를 적용한 DB만 해당 컬럼과 인덱스를 함께 제거한다.
SET @signup_nickname_ddl = CONCAT(
    'ALTER TABLE users MODIFY COLUMN nickname VARCHAR(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NOT NULL, ',
    'ADD CONSTRAINT uk_users_nickname UNIQUE (nickname)',
    IF(EXISTS(
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = DATABASE() AND table_name = 'users' AND column_name = 'nickname_key'
    ), ', DROP INDEX uk_users_nickname_key, DROP COLUMN nickname_key', '')
);
PREPARE signup_nickname_migration FROM @signup_nickname_ddl;
EXECUTE signup_nickname_migration;
DEALLOCATE PREPARE signup_nickname_migration;
