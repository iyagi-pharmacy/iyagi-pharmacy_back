package com.iyagi.iyagipharmacy_back.domain.consultation.dto;

import java.time.OffsetDateTime;

public record ConsultationMessageResponse(long jobId, Message message) {

    // 접수 응답에는 실제 저장한 사용자 메시지의 ID와 생성 시각을 돌려준다.
    public record Message(
            long messageId,
            String role,
            String text,
            OffsetDateTime createdAt
    ) {}
}