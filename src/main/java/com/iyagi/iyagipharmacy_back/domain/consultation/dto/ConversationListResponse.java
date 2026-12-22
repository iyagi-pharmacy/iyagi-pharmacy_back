package com.iyagi.iyagipharmacy_back.domain.consultation.dto;

import java.time.OffsetDateTime;
import java.util.List;

public record ConversationListResponse(
        List<Item> items, // 상담
        String nextCursor
) {
    public record Item(
            long conversationId,
            String mode,
            String title,
            OffsetDateTime updatedAt
    ) {}
}