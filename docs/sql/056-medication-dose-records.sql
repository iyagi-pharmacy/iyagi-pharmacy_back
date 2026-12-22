-- 백엔드가 사용하는 MySQL DB에서 실행한다. 시각은 UTC이며 알림을 삭제해도 복용 기록은 유지한다.
CREATE TABLE IF NOT EXISTS medication_dose_records (
    reminder_id BIGINT NOT NULL,
    scheduled_at DATETIME NOT NULL,
    medication_id BIGINT NOT NULL,
    taken_at DATETIME(6) NOT NULL,
    PRIMARY KEY (reminder_id, scheduled_at)
);
