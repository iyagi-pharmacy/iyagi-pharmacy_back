package com.iyagi.iyagipharmacy_back.domain.auth.controller;

import com.iyagi.iyagipharmacy_back.domain.auth.service.LoginSessionService;
import com.iyagi.iyagipharmacy_back.domain.user.entity.User;
import com.iyagi.iyagipharmacy_back.global.response.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** 로그인, 현재 세션 조회, 로그아웃의 공개 계약을 제공한다. */
@RestController
public class LoginController {
    public static final String COOKIE_NAME = "IYAGI_SESSION";
    private final LoginSessionService sessions;
    private final JdbcTemplate jdbc;
    private final SessionCookie cookie;

    public LoginController(LoginSessionService sessions, JdbcTemplate jdbc, SessionCookie cookie) {
        this.sessions = sessions;
        this.jdbc = jdbc;
        this.cookie = cookie;
    }

    /** 아이디와 비밀번호가 맞으면 설정한 유지 기간의 HttpOnly 쿠키를 발급한다. */
    @PostMapping("/api/auth/login")
    public ApiResponse<UserInfo> login(@Valid @RequestBody LoginRequest request, HttpServletResponse response) {
        var issued = sessions.login(request.loginId(), request.password(), request.autoLogin());
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.create(issued.token(), issued.duration()).toString());
        return ApiResponse.success(info(issued.user()));
    }

    /** 쿠키가 가리키는 현재 사용자의 역할과 담당 약국을 반환한다. */
    @GetMapping("/api/auth/me")
    public ApiResponse<UserInfo> me(@CookieValue(name = COOKIE_NAME, required = false) String token) {
        return ApiResponse.success(info(sessions.currentUser(token)));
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
        return new UserInfo(user.getId(), user.getLoginId(), user.getFullName(), user.getNickname(), user.getRole(), pharmacyId,
                user.getRegionCode(), birthDate, birthDate == null ? null : User.ageInKorea(birthDate));
    }

    public record LoginRequest(@NotBlank String loginId, @NotBlank String password, @NotNull Boolean autoLogin) { }
    public record UserInfo(Long id, String loginId, String fullName, String nickname, User.Role role, Long pharmacyId,
                           String regionCode, LocalDate birthDate, Integer age) { }
    public record CsrfInfo(String headerName, String token) { }
}
