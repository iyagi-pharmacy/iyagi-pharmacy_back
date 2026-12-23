package com.iyagi.iyagipharmacy_back.global.exception;

import org.springframework.http.HttpStatus;

/** 클라이언트에 전달할 오류 코드, HTTP 상태, 안내 문구를 관리한다. */
public enum ErrorCode {
    // 발급 기록이 없는 파일 ID에 사용한다. 다른 사용자의 파일은 FORBIDDEN으로 구분한다.
    PHOTO_NOT_FOUND(HttpStatus.NOT_FOUND, "PHOTO_NOT_FOUND", "상담 사진을 찾을 수 없습니다."),
    PAYMENT_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "PAYMENT_UNAVAILABLE", "결제 서비스에 연결할 수 없습니다."),
    PAYMENT_VERIFICATION_FAILED(HttpStatus.CONFLICT, "PAYMENT_VERIFICATION_FAILED", "결제 승인 정보를 확인할 수 없습니다."),
    PAYMENT_ATTEMPT_NOT_FOUND(HttpStatus.NOT_FOUND, "PAYMENT_ATTEMPT_NOT_FOUND", "결제 시도를 찾을 수 없습니다."),
    PROFILE_IMAGE_NOT_FOUND(HttpStatus.NOT_FOUND, "PROFILE_IMAGE_NOT_FOUND", "프로필 사진을 찾을 수 없습니다."),
    CHAT_ROOM_NOT_FOUND(HttpStatus.NOT_FOUND, "CHAT_ROOM_NOT_FOUND", "채팅방을 찾을 수 없습니다."),

    RESERVATION_NOT_FOUND(HttpStatus.NOT_FOUND, "RESERVATION_NOT_FOUND", "예약 정보를 찾을 수 없습니다."),
    RESERVATION_ACCESS_DENIED(HttpStatus.FORBIDDEN, "RESERVATION_ACCESS_DENIED", "예약에 접근할 권한이 없습니다."),
    INVALID_RESERVATION_STATUS(HttpStatus.CONFLICT, "INVALID_RESERVATION_STATUS", "현재 상태에서는 요청한 작업을 처리할 수 없습니다."),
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
    INVALID_NICKNAME(HttpStatus.BAD_REQUEST, "AUTH_005", "닉네임은 공백 없이 1~50자로 입력해 주세요."),
    INVALID_FULL_NAME(HttpStatus.BAD_REQUEST, "AUTH_006", "이름을 숫자 없이 두 글자 이상 입력해 주세요."),
    INVALID_EMAIL_CODE(HttpStatus.BAD_REQUEST, "AUTH_007", "인증코드가 올바르지 않거나 만료됐습니다."),
    EMAIL_VERIFICATION_RATE_LIMITED(HttpStatus.TOO_MANY_REQUESTS, "AUTH_008", "잠시 후 인증코드를 다시 요청해 주세요."),
    INVALID_EMAIL_VERIFICATION_TOKEN(HttpStatus.BAD_REQUEST, "AUTH_009", "이메일 인증을 다시 진행해 주세요."),
    EMAIL_DELIVERY_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "AUTH_010", "인증 메일을 보낼 수 없습니다. 잠시 후 다시 시도해 주세요."),
    INVALID_REGION_CODE(HttpStatus.BAD_REQUEST, "AUTH_011", "유효한 시·군·구를 선택해 주세요."),
    GOOGLE_LOGIN_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "GOOGLE_LOGIN_UNAVAILABLE", "구글 로그인을 완료할 수 없습니다."),
    NAVER_LOGIN_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "NAVER_LOGIN_UNAVAILABLE", "네이버 로그인을 완료할 수 없습니다."),
    KAKAO_LOGIN_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "KAKAO_LOGIN_UNAVAILABLE", "카카오 로그인을 완료할 수 없습니다."),
    SOCIAL_SIGNUP_EXPIRED(HttpStatus.CONFLICT, "SOCIAL_SIGNUP_EXPIRED", "소셜 로그인을 다시 시작해 주세요."),
    SOCIAL_SCHEMA_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "SOCIAL_SCHEMA_UNAVAILABLE", "현재 소셜 로그인을 이용할 수 없습니다."),
    SOCIAL_ACCOUNT_ALREADY_LINKED(HttpStatus.CONFLICT, "SOCIAL_ACCOUNT_ALREADY_LINKED", "이미 연결된 소셜 계정입니다."),
    INVALID_CREDENTIALS(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "아이디 또는 비밀번호를 확인해주세요."),
    UNAUTHENTICATED(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "로그인이 필요합니다."),
    SESSION_EXPIRED(HttpStatus.UNAUTHORIZED, "SESSION_EXPIRED", "로그인이 만료되었습니다."),
    FORBIDDEN(HttpStatus.FORBIDDEN, "FORBIDDEN", "접근 권한이 없습니다."),
    CONVERSATION_NOT_FOUND(HttpStatus.NOT_FOUND, "CONVERSATION_NOT_FOUND", "상담방을 찾을 수 없습니다."),
    INVALID_MEDICATION_IMAGE(HttpStatus.BAD_REQUEST, "INVALID_MEDICATION_IMAGE", "올바른 JPG 또는 PNG 약 사진 한 장을 첨부해 주세요."),
    MEDICATION_IMAGE_NOT_FOUND(HttpStatus.NOT_FOUND, "MEDICATION_IMAGE_NOT_FOUND", "복용약 사진을 찾을 수 없습니다."),
    WEB_PUSH_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "WEB_PUSH_UNAVAILABLE", "웹 푸시 설정을 사용할 수 없습니다."),
    WEB_PUSH_SUBSCRIPTION_NOT_FOUND(HttpStatus.NOT_FOUND, "WEB_PUSH_SUBSCRIPTION_NOT_FOUND", "푸시 구독을 찾을 수 없습니다."),
    WEB_PUSH_SUBSCRIPTION_EXPIRED(HttpStatus.GONE, "WEB_PUSH_SUBSCRIPTION_EXPIRED", "푸시 구독이 만료되었습니다."),
    WEB_PUSH_SEND_FAILED(HttpStatus.BAD_GATEWAY, "WEB_PUSH_SEND_FAILED", "푸시 발송에 실패했습니다."),
    REMINDER_NOT_FOUND(HttpStatus.NOT_FOUND, "REMINDER_NOT_FOUND", "복약 알림을 찾을 수 없습니다."),
    MEDICATION_NOT_FOUND(HttpStatus.NOT_FOUND, "MEDICATION_NOT_FOUND", "복용약을 찾을 수 없습니다."),
    MEDICATION_PROFILE_NOT_FOUND(HttpStatus.NOT_FOUND, "MEDICATION_PROFILE_NOT_FOUND", "복약 대상을 찾을 수 없습니다."),
    DRUG_PRODUCT_NOT_FOUND(HttpStatus.NOT_FOUND, "DRUG_PRODUCT_NOT_FOUND", "의약품을 찾을 수 없습니다."),
    PHARMACY_NOT_FOUND(HttpStatus.NOT_FOUND, "PHARMACY_NOT_FOUND", "약국을 찾을 수 없습니다."),
    PHARMACY_SEARCH_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "PHARMACY_SEARCH_UNAVAILABLE",
            "약국 정보를 불러올 수 없습니다. 잠시 후 다시 시도해 주세요."),
    PHARMACY_ACCESS_DENIED(HttpStatus.FORBIDDEN, "PHARMACY_ACCESS_DENIED", "담당 약국에 접근할 수 없습니다."),
    PARTNERSHIP_DUPLICATE(HttpStatus.CONFLICT, "PARTNERSHIP_DUPLICATE", "이미 심사 중이거나 승인된 약국입니다."),
    PARTNERSHIP_NOT_FOUND(HttpStatus.NOT_FOUND, "PARTNERSHIP_NOT_FOUND", "제휴 신청을 찾을 수 없습니다."),
    PARTNERSHIP_INVALID_FILE(HttpStatus.BAD_REQUEST, "PARTNERSHIP_INVALID_FILE", "JPG, PNG 또는 PDF 서류를 첨부해 주세요."),
    PARTNERSHIP_INVALID_STATE(HttpStatus.CONFLICT, "PARTNERSHIP_INVALID_STATE", "이미 심사된 신청입니다."),
    PARTNERSHIP_ACTIVE_RESERVATIONS(HttpStatus.CONFLICT, "PARTNERSHIP_ACTIVE_RESERVATIONS", "진행 중인 예약이 있어 제휴를 해지할 수 없습니다."),
    PHARMACY_EXTERNAL_CODE_DUPLICATED(HttpStatus.CONFLICT, "PHARMACY_EXTERNAL_CODE_DUPLICATED", "이미 제휴된 약국입니다."),
    PHARMACY_STAFF_ALREADY_ASSIGNED(HttpStatus.CONFLICT, "PHARMACY_STAFF_ALREADY_ASSIGNED", "이미 담당 약국이 연결된 계정입니다."),
    REJECTION_REASON_REQUIRED(HttpStatus.BAD_REQUEST, "REJECTION_REASON_REQUIRED", "반려 사유를 1~500자로 입력해 주세요."),
    PARTNERSHIP_DOCUMENT_NOT_FOUND(HttpStatus.NOT_FOUND, "PARTNERSHIP_DOCUMENT_NOT_FOUND", "증빙 서류를 찾을 수 없습니다."),
    ADMIN_ACCESS_DENIED(HttpStatus.FORBIDDEN, "ADMIN_ACCESS_DENIED", "관리자 권한이 필요합니다.");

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
