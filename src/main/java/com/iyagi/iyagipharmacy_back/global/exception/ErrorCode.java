package com.iyagi.iyagipharmacy_back.global.exception;

import org.springframework.http.HttpStatus;

/** 클라이언트에 전달할 오류 코드, HTTP 상태, 안내 문구를 관리한다. */
public enum ErrorCode {
    // 여러 API가 공통으로 반환하는 오류다.
    INVALID_INPUT(HttpStatus.BAD_REQUEST, "COMMON_001", "입력값이 올바르지 않습니다."),
    ACCESS_DENIED(HttpStatus.FORBIDDEN, "COMMON_002", "접근 권한이 없습니다."),
    INTERNAL_SERVER_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "COMMON_003", "서버 내부 오류가 발생했습니다."),
    UPLOAD_TOO_LARGE(HttpStatus.CONTENT_TOO_LARGE, "COMMON_004", "파일 크기가 허용 한도를 초과했습니다."),
    // 가입 화면에서 관련 입력 항목의 오류를 구분하는 코드다.
    SIGNUP_DUPLICATE_LOGIN_ID(HttpStatus.CONFLICT, "AUTH_001", "이미 사용 중인 아이디입니다."),
    SIGNUP_DUPLICATE_EMAIL(HttpStatus.CONFLICT, "AUTH_002", "이미 사용 중인 이메일입니다."),
    INVALID_PROFILE_IMAGE(HttpStatus.BAD_REQUEST, "AUTH_003", "올바른 JPG 또는 PNG 프로필 사진 한 장을 첨부해 주세요."),
    SIGNUP_DUPLICATE_NICKNAME(HttpStatus.CONFLICT, "AUTH_004", "이미 사용 중인 닉네임입니다."),
    INVALID_NICKNAME(HttpStatus.BAD_REQUEST, "AUTH_005", "공백만으로 된 닉네임은 사용할 수 없으며 최대 50자까지 입력할 수 있습니다."),
    INVALID_FULL_NAME(HttpStatus.BAD_REQUEST, "AUTH_006", "이름을 숫자 없이 두 글자 이상 입력해 주세요.");

    private final HttpStatus status;
    private final String code;
    private final String message;

    ErrorCode(HttpStatus status, String code, String message) {
        this.status = status;
        this.code = code;
        this.message = message;
    }

    public HttpStatus getStatus() {
        return status;
    }

    public String getCode() {
        return code;
    }

    public String getMessage() {
        return message;
    }
}
