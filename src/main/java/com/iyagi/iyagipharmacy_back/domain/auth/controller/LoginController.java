package com.iyagi.iyagipharmacy_back.domain.auth.controller;

import com.iyagi.iyagipharmacy_back.domain.auth.dto.ProfileUpdateRequest;
import com.iyagi.iyagipharmacy_back.domain.auth.service.LoginSessionService;
import com.iyagi.iyagipharmacy_back.domain.auth.service.ProfileService;
import com.iyagi.iyagipharmacy_back.domain.user.entity.User;
import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import com.iyagi.iyagipharmacy_back.global.exception.ErrorCode;
import com.iyagi.iyagipharmacy_back.global.response.ApiResponse;
import com.iyagi.iyagipharmacy_back.global.storage.FileStorageService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** 로그인, 현재 세션 조회, 로그아웃의 공개 계약을 제공한다. */
@RestController
public class LoginController {
    public static final String COOKIE_NAME = "IYAGI_SESSION";
    private static final String PROFILE_IMAGE_PATH = "/api/auth/me/profile-image";
    private final LoginSessionService sessions;
    private final JdbcTemplate jdbc;
    private final SessionCookie cookie;
    private final FileStorageService storage;
    private final ProfileService profiles;

    public LoginController(LoginSessionService sessions, JdbcTemplate jdbc, SessionCookie cookie,
                           FileStorageService storage, ProfileService profiles) {
        this.sessions = sessions;
        this.jdbc = jdbc;
        this.cookie = cookie;
        this.storage = storage;
        this.profiles = profiles;
    }

    /** 아이디와 비밀번호가 맞으면 설정한 유지 기간의 HttpOnly 쿠키를 발급한다. */
    @PostMapping("/api/auth/login")
    public ApiResponse<UserInfo> login(@Valid @RequestBody LoginRequest request, HttpServletResponse response) {
        var issued = sessions.login(request.loginId(), request.password(), request.autoLogin());
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.create(issued.token(), issued.duration()).toString());
        return ApiResponse.success(info(issued.user()));
    }

    /** 현재 사용자의 마이페이지 표시 정보, 역할, 담당 약국을 반환한다. */
    @GetMapping("/api/auth/me")
    public ApiResponse<UserInfo> me(@CookieValue(name = COOKIE_NAME, required = false) String token) {
        return ApiResponse.success(info(sessions.currentUser(token)));
    }

    /** JSON 프로필 정보와 선택 사진 한 장으로 본인 계정을 수정한다. */
    @PutMapping(path = "/api/auth/me/profile", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<UserInfo> updateProfile(@AuthenticationPrincipal User user,
            @Valid @RequestPart("profile") ProfileUpdateRequest request,
            @RequestPart(name = "profileImage", required = false) List<MultipartFile> images) {
        if (images != null && images.size() > 1) {
            throw new BusinessException(ErrorCode.INVALID_PROFILE_IMAGE);
        }
        MultipartFile image = images == null || images.isEmpty() ? null : images.getFirst();
        return ApiResponse.success(info(profiles.update(user.getId(), request, image)));
    }

    /** 세션에서 확인한 본인의 프로필 사진을 비공개 저장소에서 내려준다. */
    @GetMapping(PROFILE_IMAGE_PATH)
    public ResponseEntity<Resource> profileImage(@AuthenticationPrincipal User user) {
        String key = user.getProfileImageStorageKey();
        MediaType type;
        if (key != null && key.endsWith(".png")) {
            type = MediaType.IMAGE_PNG;
        } else if (key != null && (key.endsWith(".jpg") || key.endsWith(".jpeg"))) {
            type = MediaType.IMAGE_JPEG;
        } else {
            throw new BusinessException(ErrorCode.PROFILE_IMAGE_NOT_FOUND);
        }
        try {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(type).body(storage.load(key));
        } catch (BusinessException exception) {
            // 저장소에서 파일이 사라진 경우에도 프로필 사진 없음으로 응답한다.
            if (exception.getErrorCode() == ErrorCode.PARTNERSHIP_DOCUMENT_NOT_FOUND) {
                throw new BusinessException(ErrorCode.PROFILE_IMAGE_NOT_FOUND);
            }
            throw exception;
        }
    }

    /** 세션 유무와 관계없이 쿠키를 만료시키고 가능한 서버 세션을 철회한다. */
    @PostMapping("/api/auth/logout")
    public ApiResponse<Void> logout(@CookieValue(name = COOKIE_NAME, required = false) String token,
                                    HttpServletResponse response) {
        sessions.logout(token);
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.create("", Duration.ZERO).toString());
        return ApiResponse.successWithoutData();
    }

    /** 브라우저가 상태 변경 요청에 보낼 CSRF 헤더 값을 발급한다. */
    @GetMapping("/api/auth/csrf")
    public ApiResponse<CsrfInfo> csrf(HttpServletRequest request) {
        CsrfToken token = (CsrfToken) request.getAttribute(CsrfToken.class.getName());
        return ApiResponse.success(new CsrfInfo(token.getHeaderName(), token.getToken()));
    }

    private UserInfo info(User user) {
        Long pharmacyId = null;
        if (user.getRole() == User.Role.PHARMACY_STAFF) {
            List<Long> ids = jdbc.query("SELECT id FROM pharmacies WHERE staff_user_id = ?", (rs, row) -> rs.getLong(1),
                    user.getId());
            pharmacyId = ids.isEmpty() ? null : ids.getFirst();
        }
        LocalDate birthDate = user.getBirthDate();
        // 사진이 등록된 계정에만 본인 사진 조회 URL을 제공한다.
        String profileImageUrl = user.getProfileImageStorageKey() == null ? null : PROFILE_IMAGE_PATH;
        return new UserInfo(user.getId(), user.getLoginId(), user.getFullName(), user.getNickname(), user.getRole(), pharmacyId,
                user.getRegionCode(), birthDate, birthDate == null ? null : User.ageInKorea(birthDate),
                user.getEmail(), user.getPhoneNumber(), profileImageUrl);
    }

    public record LoginRequest(@NotBlank String loginId, @NotBlank String password, @NotNull Boolean autoLogin) { }
    public record UserInfo(Long id, String loginId, String fullName, String nickname, User.Role role, Long pharmacyId,
                           String regionCode, LocalDate birthDate, Integer age, String email, String phoneNumber,
                           String profileImageUrl) { }
    public record CsrfInfo(String headerName, String token) { }
}
