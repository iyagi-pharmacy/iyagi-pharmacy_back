-- #45 상담 사진 전용 비공개 파일. 배포 전에 한 번 적용한다.
CREATE TABLE consultation_photos (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    mime VARCHAR(16) NOT NULL,
    size_bytes INT NOT NULL,
    -- 서명된 업로드 URL의 만료 시각을 유닉스 시간(초)으로 저장한다.
    expires_at BIGINT NOT NULL,
    -- 업로드 전에는 NULL이며 저장 후에는 서버 내부 상대 경로를 보관한다.
    storage_key VARCHAR(255),
    -- 업로드 완료 API에서 저장된 이미지를 검증하면 TRUE로 변경한다.
    verified BOOLEAN NOT NULL DEFAULT FALSE
);
