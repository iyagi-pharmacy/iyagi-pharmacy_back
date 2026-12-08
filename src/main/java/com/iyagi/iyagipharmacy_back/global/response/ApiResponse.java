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

    public static ApiResponse<Void> successWithoutData() {
        return new ApiResponse<>(true, null, null, null);
    }

    public static ApiResponse<Void> failure(String code, String message) {
        return new ApiResponse<>(false, null, code, message);
    }
}
