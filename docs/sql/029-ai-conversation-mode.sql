-- 이슈 #29: AI 상담방의 초기 상담 모드를 저장한다.
-- 적용 시점: 새 백엔드 배포 전, 상담 쓰기를 중지한 상태에서 1회 실행한다.
-- 적용 조건: mode 컬럼이 없고 ai_conversations 테이블이 비어 있어야 한다.
ALTER TABLE ai_conversations
    ADD COLUMN mode VARCHAR(32) NOT NULL;

/*
-- 1단계: 기존 상담을 보존하면서 mode 컬럼을 추가한다.
ALTER TABLE ai_conversations
    ADD COLUMN mode VARCHAR(32) NULL;

-- 2단계 전 확인: 유형을 채워야 하는 기존 상담 건수다.
SELECT COUNT(*) AS conversations_without_mode
FROM ai_conversations
WHERE mode IS NULL;

-- 기존 상담이 모두 증상 상담임을 확인한 경우에만 실행한다.
UPDATE ai_conversations
SET mode = 'SYMPTOM'
WHERE mode IS NULL;

-- 누락 건수가 0인지 확인한 뒤 필수 컬럼으로 확정한다.
SELECT COUNT(*) AS conversations_without_mode
FROM ai_conversations
WHERE mode IS NULL;

ALTER TABLE ai_conversations
    MODIFY COLUMN mode VARCHAR(32) NOT NULL;
*/