package com.iyagi.iyagipharmacy_back.domain.consultation.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Null;
import java.util.List;

public record ConsultationMessageRequest(
        @NotNull ConsultationMode mode,
        @NotBlank String text,
        @NotBlank String clientMessageId,
        @Positive Long fileId,
        @Positive Long selectedProductId,
        // 병용 확인용 배열은 사진 후보 선택에 사용할 수 없다.
        @Null List<Long> productIds
) {
    public static final String PRODUCT_OVERVIEW = "이 약의 기본 정보를 알려주세요.";

    // 사진만 보낸 경우에도 기존 메시지와 같은 형식으로 이력을 남긴다.
    public ConsultationMessageRequest {
        if (mode == ConsultationMode.PHOTO && fileId != null && (text == null || text.isBlank())) {
            text = "사진 속 의약품 후보를 찾아주세요.";
        } else if (mode == ConsultationMode.PHOTO && selectedProductId != null && (text == null || text.isBlank())) {
            text = PRODUCT_OVERVIEW;
        }
    }
}
