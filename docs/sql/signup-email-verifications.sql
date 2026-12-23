-- 기존 MySQL에 가입 이메일 인증 기록을 추가한다. 서버는 이 테이블을 validate 모드로 확인한다.
CREATE TABLE IF NOT EXISTS signup_email_verifications (
    email VARCHAR(254) NOT NULL PRIMARY KEY,
    code_hash VARCHAR(64),
    code_expires_at DATETIME(6),
    failed_attempts INT NOT NULL,
    last_sent_at DATETIME(6),
    send_window_started_at DATETIME(6),
    sends_in_window INT NOT NULL,
    token_hash VARCHAR(64),
    token_expires_at DATETIME(6)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
