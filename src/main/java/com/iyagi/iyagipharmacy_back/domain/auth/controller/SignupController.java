package com.iyagi.iyagipharmacy_back.domain.auth.controller;

import com.iyagi.iyagipharmacy_back.domain.auth.dto.SignupRequest;
import com.iyagi.iyagipharmacy_back.domain.auth.service.SignupService;
import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import com.iyagi.iyagipharmacy_back.global.exception.ErrorCode;
import com.iyagi.iyagipharmacy_back.global.response.ApiResponse;
import org.springframework.web.bind.annotation.PathVariable;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** 기본 회원가입 요청을 받고, 요청 형식에 관계없이 같은 가입 서비스에 넘긴다. */
@RestController
public class SignupController {

    private final SignupService signupService;

    public SignupController(SignupService signupService) {
        this.signupService = signupService;
    }

    /** 사용 가능 여부는 두 경우 모두 정상 조회 결과로 돌려준다. */
    @GetMapping("/api/auth/nickname-availability")
    public ApiResponse<NicknameAvailability> nicknameAvailability(
            @RequestParam(name = "nickname", required = false) String nickname) {
        boolean available = signupService.isNicknameAvailable(nickname);
        String message = available ? "사용 가능한 닉네임입니다." : ErrorCode.SIGNUP_DUPLICATE_NICKNAME.getMessage();
        return ApiResponse.success(new NicknameAvailability(available), message);
    }

    /** 공개 확인과 최종 가입이 같은 규칙으로 아이디를 비교한다. */
    @GetMapping("/api/auth/login-id-availability")
    public ApiResponse<LoginIdAvailability> loginIdAvailability(
            @RequestParam(name = "loginId", required = false) String loginId) {
        boolean available = signupService.isLoginIdAvailable(loginId);
        return ApiResponse.success(new LoginIdAvailability(available),
                available ? "사용 가능한 아이디입니다." : ErrorCode.SIGNUP_DUPLICATE_LOGIN_ID.getMessage());
    }

    /** 아이디 중복 확인의 데이터 부분이다. */
    public record LoginIdAvailability(boolean available) {
    }

    /** 닉네임 중복 확인의 데이터 부분이다. */
    public record NicknameAvailability(boolean available) {
    }

    /** 가입 정보만 담은 JSON 요청을 처리한다. */
    @PostMapping(path = {"/api/auth/signup", "/api/auth/{mode:social-signup}"}, consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<Void> signup(@Valid @RequestBody SignupRequest request,
            @PathVariable(required = false) String mode, HttpServletRequest http) {
        return completeSignup(request, null, mode, http);
    }

    /** JSON 가입 정보와 선택 사진을 각각 멀티파트로 받는다. */
    @PostMapping(path = {"/api/auth/signup", "/api/auth/{mode:social-signup}"}, consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<Void> signupWithOptionalImage(
            @Valid @RequestPart("signup") SignupRequest request,
            @RequestPart(name = "profileImage", required = false) List<MultipartFile> profileImages,
            @PathVariable(required = false) String mode, HttpServletRequest http) {
        // 같은 이름의 사진 파트가 여러 개 들어오면 임의로 하나를 선택하지 않고 거절한다.
        if (profileImages != null && profileImages.size() > 1) {
            throw new BusinessException(ErrorCode.INVALID_PROFILE_IMAGE);
        }
        MultipartFile profileImage = profileImages == null || profileImages.isEmpty() ? null : profileImages.getFirst();
        return completeSignup(request, profileImage, mode, http);
    }

    private ApiResponse<Void> completeSignup(SignupRequest request, MultipartFile image, String mode, HttpServletRequest http) {
        if (mode == null) {
            signupService.signup(request, image, null);
            return ApiResponse.successWithoutData();
        }
        var session = http.getSession(false);
        var attempt = session == null ? null : (OAuthController.Attempt) session.getAttribute(OAuthController.STATE_KEY);
        var pending = attempt == null ? null : attempt.pending().get();
        if (pending == null || !pending.id().equals(http.getHeader("X-Signup-Attempt"))) {
            throw new BusinessException(ErrorCode.SOCIAL_SIGNUP_EXPIRED);
        }
        signupService.signup(request, image, pending.identity());
        attempt.pending().compareAndSet(pending, null);
        return ApiResponse.successWithoutData();
    }
}
