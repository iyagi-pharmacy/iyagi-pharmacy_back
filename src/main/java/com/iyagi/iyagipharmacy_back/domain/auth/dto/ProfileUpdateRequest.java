package com.iyagi.iyagipharmacy_back.domain.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** 마이페이지 프로필 폼에서 저장하는 닉네임, 휴대전화 번호, 거주 지역이다. */
public record ProfileUpdateRequest(
        String nickname,
        @NotBlank @Pattern(regexp = SignupRequest.PHONE_PATTERN, message = SignupRequest.PHONE_MESSAGE)
        String phoneNumber,
        @NotBlank @Size(max = 20) String regionCode
) { }
