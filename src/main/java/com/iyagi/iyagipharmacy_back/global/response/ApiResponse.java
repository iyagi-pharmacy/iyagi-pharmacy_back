package com.iyagi.iyagipharmacy_back.global.response;

public record ApiResponse<T>(
        boolean success,
        T data,
        String code,
        String message
) {

    public static <T> ApiResponse<T> success(T data) {
        return new ApiResponse<>(true, data, null, null);
    }

    /** 조회는 성공했지만 결과를 설명하는 안내가 필요한 경우 함께 반환한다. */
    public static <T> ApiResponse<T> success(T data, String message) {
        return new ApiResponse<>(true, data, null, message);
    }

    public static ApiResponse<Void> successWithoutData() {
        return new ApiResponse<>(true, null, null, null);
    }

    public static ApiResponse<Void> failure(String code, String message) {
        return new ApiResponse<>(false, null, code, message);
    }
}
