package com.iyagi.iyagipharmacy_back.domain.consultation.dto;

import java.time.OffsetDateTime;
import java.util.List;

public record ConversationDetailResponse(
        long conversationId,
        String mode,
        String title,
        OffsetDateTime updatedAt,
        List<Message> messages,
        List<ResultCard> results
) {
    public record Message(
            long messageId,
            Long jobId,
            String role,
            String text,
            OffsetDateTime createdAt,
            List<Attachment> attachments,
            String replyErrorCode,
            Long selectedProductId
    ) {}

    // 이전 상담에서는 첨부 파일명만 표시한다.
    // 원본 사진 URL과 저장소 키는 응답에서 제외한다.
    public record Attachment(String fileName) {}

    // 어떤 답변에서 나온 카드인지 알 수 있도록 메시지 ID와 공식 출처를 함께 반환한다.
    public record ResultCard(
            long messageId,
            String title,
            String description,
            String sourceName,
            String sourceUrl,
            Long productId,
            String precautions,
            String directions,
            String adverseEffects,
            String name,
            String type,
            List<ConsultationCard.Clue> matchedClues,
            List<ConsultationCard.Source> sources
    ) {}
}