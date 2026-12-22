-- 기존 상담은 제목을 직접 변경하기 전까지 유형과 번호를 표시한다. 배포 전에 한 번 실행한다.
ALTER TABLE iyagi.ai_conversations
    ADD COLUMN title VARCHAR(50) NULL,
    ADD COLUMN title_source VARCHAR(12) NULL;
