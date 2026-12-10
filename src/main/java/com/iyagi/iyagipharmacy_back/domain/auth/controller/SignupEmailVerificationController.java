package com.iyagi.iyagipharmacy_back.domain.auth.controller;

import com.iyagi.iyagipharmacy_back.domain.auth.service.SignupEmailVerificationService;
import com.iyagi.iyagipharmacy_back.global.response.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 가입 첫 단계의 이메일 인증 메일 발송과 코드 확인 API다. */
@RestController
@RequestMapping(path = "/api/auth/email-verifications", consumes = MediaType.APPLICATION_JSON_VALUE)
public class SignupEmailVerificationController {

    private final SignupEmailVerificationService verificationService;

    public SignupEmailVerificationController(SignupEmailVerificationService verificationService) {
        this.verificationService = verificationService;
    }

    /** 이메일로 코드를 보내고 화면이 표시할 만료 시간과 재발송 대기 시간을 반환한다. */
    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ApiResponse<CodeSent> send(@Valid @RequestBody SendRequest request, HttpServletRequest http) {
        verificationService.sendCode(request.email(), http.getRemoteAddr());
        return ApiResponse.success(new CodeSent(SignupEmailVerificationService.CODE_LIFETIME.toSeconds(),
                SignupEmailVerificationService.RESEND_DELAY.toSeconds()), "이메일로 인증코드를 보냈습니다.");
    }

    /** 입력한 코드를 확인하고 최종 가입에 제출할 토큰을 반환한다. */
    @PostMapping("/confirm")
    public ApiResponse<VerifiedEmail> confirm(@Valid @RequestBody ConfirmRequest request) {
        return ApiResponse.success(new VerifiedEmail(verificationService.confirmCode(request.email(), request.code())));
    }

    public record SendRequest(@NotBlank @Email @Size(max = 254) String email) {
    }

    // 코드의 첫 숫자가 0이어도 보존할 수 있도록 문자열로 받는다.
    public record ConfirmRequest(@NotBlank @Email @Size(max = 254) String email,
                                 @NotBlank @Pattern(regexp = "[0-9]{6}") String code) {
    }

    public record CodeSent(long expiresInSeconds, long resendAfterSeconds) {
    }

    public record VerifiedEmail(String emailVerificationToken) {
    }
}
