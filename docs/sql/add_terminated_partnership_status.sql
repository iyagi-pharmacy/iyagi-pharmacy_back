-- 승인된 제휴 해지 상태를 신청 이력에 저장할 수 있도록 허용한다.
-- 기존 세 상태는 유지하고 TERMINATED만 추가한다.
ALTER TABLE pharmacy_partnership_applications
    DROP CHECK chk_partnership_status,
    ADD CONSTRAINT chk_partnership_status
        CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'TERMINATED'));
