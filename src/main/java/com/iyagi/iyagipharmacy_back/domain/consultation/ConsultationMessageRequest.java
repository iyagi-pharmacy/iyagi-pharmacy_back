package com.iyagi.iyagipharmacy_back.domain.consultation;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

// 메시지 요청 형식
public record ConsultationMessageRequest(
        @NotNull ConsultationController.Mode mode,
        @NotBlank String text,
        @NotBlank String clientMessageId
) {}