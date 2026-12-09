package com.iyagi.iyagipharmacy_back.domain.auth.dto;

import com.iyagi.iyagipharmacy_back.domain.user.entity.User.Gender;
import com.iyagi.iyagipharmacy_back.domain.user.entity.UserConsent.Type;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

/** 기본 회원가입에 필요한 계정·개인 정보와 필수 약관 동의를 검증하는 요청 DTO다. */
public record SignupRequest(
        @NotBlank @Size(max = 64) String loginId,
        @NotBlank @Email @Size(max = 254) String email,
        @NotBlank @Size(min = 8, max = 72) String password,
        @NotBlank @Size(max = 100) String fullName,
        @NotBlank @Size(max = 50) String nickname,
        @NotNull @Min(1) @Max(120) Integer age,
        @NotNull Gender gender,
        @NotBlank @Size(max = 32) String phoneNumber,
        @NotBlank @Size(max = 20) String regionCode,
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
