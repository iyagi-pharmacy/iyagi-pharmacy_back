package com.iyagi.iyagipharmacy_back.global.response;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.Map;
import java.util.UUID;

public record ApiResponse<T>(
        boolean success,
        T data,
        String code,
        String message,
        @JsonInclude(JsonInclude.Include.NON_NULL) Map<String, String> fieldErrors,
        @JsonInclude(JsonInclude.Include.NON_NULL) String requestId
) {

    // 별도 안내 메시지가 없는 성공 응답은 데이터만 반환한다.
    public static <T> ApiResponse<T> success(T data) {
        return new ApiResponse<>(true, data, null, null);
    }
    
    // 기존 성공 응답에서는 오류 전용 필드가 JSON에 추가되지 않는다.
    public ApiResponse(boolean success, T data, String code, String message) {
        this(success, data, code, message, null, null);
    }

    /** 조회는 성공했지만 결과를 설명하는 안내가 필요한 경우 함께 반환한다. */
    public static <T> ApiResponse<T> success(T data, String message) {
        return new ApiResponse<>(true, data, null, message);
    }

    public static ApiResponse<Void> successWithoutData() {
        return new ApiResponse<>(true, null, null, null);
    }

    // 인증 실패나 없는 상담방처럼 특정 입력 필드와 관계없는 오류는 빈 객체를 반환한다.
    public static ApiResponse<Void> failure(String code, String message) {
        return failure(code, message, Map.of());
    }

    // 오류 응답마다 식별자를 발급하고, 입력 오류가 있으면 필드별 사유를 함께 전달한다.
    public static ApiResponse<Void> failure(
            String code, String message, Map<String, String> fieldErrors
    ) {
        return new ApiResponse<>(
                false, null, code, message, fieldErrors, UUID.randomUUID().toString()
        );
    }
}
