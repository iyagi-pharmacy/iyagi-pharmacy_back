package com.iyagi.iyagipharmacy_back.global.config;

import com.iyagi.iyagipharmacy_back.domain.auth.controller.LoginController;
import com.iyagi.iyagipharmacy_back.domain.auth.service.LoginSessionService;
import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import com.iyagi.iyagipharmacy_back.global.exception.ErrorCode;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/** 세션 쿠키를 서버 저장 기록과 대조해 보호 API의 인증 주체를 설정한다. */
public class SessionAuthenticationFilter extends OncePerRequestFilter {
    public static final String SESSION_ERROR_ATTRIBUTE = "iyagi.session.error";
    private final LoginSessionService sessions;

    public SessionAuthenticationFilter(LoginSessionService sessions) { this.sessions = sessions; }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Cookie[] cookies = request.getCookies();
        if (cookies != null) {
            for (Cookie cookie : cookies) {
                if (!LoginController.COOKIE_NAME.equals(cookie.getName())) continue;
                try {
                    var user = sessions.currentUser(cookie.getValue());
                    var authority = new SimpleGrantedAuthority("ROLE_" + user.getRole().name());
                    SecurityContextHolder.getContext().setAuthentication(
                            new UsernamePasswordAuthenticationToken(user, null, List.of(authority)));
                } catch (BusinessException exception) {
                    if (exception.getErrorCode() == ErrorCode.SESSION_EXPIRED) {
                        request.setAttribute(SESSION_ERROR_ATTRIBUTE, ErrorCode.SESSION_EXPIRED);
                    }
                }
                break;
            }
        }
        chain.doFilter(request, response);
    }
}
