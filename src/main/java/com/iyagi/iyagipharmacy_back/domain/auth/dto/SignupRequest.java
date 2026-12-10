package com.iyagi.iyagipharmacy_back.domain.auth.dto;

import com.iyagi.iyagipharmacy_back.domain.user.entity.User.Gender;
import com.iyagi.iyagipharmacy_back.domain.user.entity.UserConsent.Type;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;

/** 기본 회원가입에 필요한 계정·개인 정보와 필수 약관 동의를 검증하는 요청 DTO다. */
public record SignupRequest(
        @NotBlank @Size(max = 64) String loginId,
        @NotBlank @Email @Size(max = 254) String email,
        @NotBlank @Size(min = 8, max = 72)
        @Pattern(regexp = "(?=.*[A-Z])(?=.*[a-z])(?=.*[\\p{P}\\p{S}]).+",
                message = "영문 대문자·소문자·특수문자를 모두 포함해야 합니다.")
        String password,
        @NotBlank @Size(max = 100)
        @Pattern(regexp = "[^\\p{Nd}]+", message = "이름에는 숫자를 사용할 수 없습니다.")
        String fullName,
        // 닉네임 길이와 공백 처리는 중복 조회와 같은 서비스 규칙으로 검증한다.
        String nickname,
        // JSON의 소수 부분을 보존해, 정수로 잘려 저장되기 전에 검증한다.
        @NotNull @Min(1) @Max(120) @Digits(integer = 3, fraction = 0) BigDecimal age,
        @NotNull Gender gender,
        @NotBlank
        // 010은 11자리, 기존 01X 식별번호는 10~11자리를 받는다.
        @Pattern(regexp = "(?:010[0-9]{8}|01[16789][0-9]{7,8}|010-[0-9]{4}-[0-9]{4}|01[16789]-[0-9]{3,4}-[0-9]{4})",
                message = "010은 11자리, 011·016·017·018·019는 10~11자리 휴대전화 번호를 입력해 주세요.")
        String phoneNumber,
        @NotBlank @Size(max = 20) String regionCode,
        // 이메일 코드 확인 후 발급받은 일회용 가입 증명이다.
        @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{43}") String emailVerificationToken,
        // 동의가 두 건인지 여기서 확인하고, 서로 다른 필수 유형인지는 서비스에서 확인한다.
        @NotNull @Size(min = 2, max = 2) List<@NotNull @Valid Consent> consents
) {

    /** 사용자가 동의한 약관 종류와 가입 시점에 표시한 문서 버전이다. */
    public record Consent(
            @NotNull Type type,
            @NotBlank @Size(max = 64) String documentVersion
    ) {
    }
}
