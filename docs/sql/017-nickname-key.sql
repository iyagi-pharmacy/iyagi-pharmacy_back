-- 이전 버전 이력이다. 현재 코드는 signup-nickname-no-whitespace.sql을 사용한다.
-- MySQL 8의 iyagi 개발 DB에서 실행한다. 적용 전 가입 요청을 중지한다.
-- 아래 조회 결과에 중복 그룹이나 빈 키가 있으면 먼저 처리한 뒤 DDL을 실행한다.
SELECT COUNT(*) AS invalid_nickname_groups
FROM (
    SELECT REGEXP_REPLACE(nickname, '[[:space:]]+', '') COLLATE utf8mb4_0900_bin AS nickname_key
    FROM users
    GROUP BY nickname_key
    HAVING nickname_key = '' OR COUNT(*) > 1
) AS invalid_nicknames;

-- 표시용 닉네임을 보존하고, MySQL의 공백 없는 비교 키를 별도로 저장한다.
ALTER TABLE users
    ADD COLUMN nickname_key VARCHAR(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NULL;

UPDATE users SET nickname_key = REGEXP_REPLACE(nickname, '[[:space:]]+', '')
WHERE nickname_key IS NULL;

-- 거의 동시에 들어온 요청도 서로 다른 공백 표기로 같은 닉네임을 저장할 수 없게 막는다.
ALTER TABLE users
    MODIFY COLUMN nickname_key VARCHAR(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NOT NULL,
    ADD CONSTRAINT uk_users_nickname_key UNIQUE (nickname_key);
