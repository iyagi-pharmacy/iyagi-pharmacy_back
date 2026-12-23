package com.iyagi.iyagipharmacy_back.global.config;

import com.iyagi.iyagipharmacy_back.domain.auth.service.LoginSessionService;
import com.iyagi.iyagipharmacy_back.global.exception.ErrorCode;
import com.iyagi.iyagipharmacy_back.global.response.ApiResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.web.filter.OncePerRequestFilter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.core.context.SecurityContextHolder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import tools.jackson.databind.ObjectMapper;

import java.util.Arrays;
import java.util.List;

/** 공개 가입 경로와 인증이 필요한 경로를 구분하는 보안 설정이다. */
@Configuration
public class SecurityConfig {
    private static final Logger log = LoggerFactory.getLogger(SecurityConfig.class);

    /** 회원가입과 가입 전 확인 API를 비로그인으로 허용한다. */
    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, CorsConfigurationSource corsConfigurationSource,
                                             LoginSessionService sessions,
                                             ObjectMapper objectMapper,
                                             @Value("${app.auth.cookie-secure:false}") boolean secureCookie,
                                             @Value("${app.auth.same-site:Lax}") String sameSite) {
        // 인증 쿠키와 CSRF 쿠키가 같은 사이트·HTTPS 정책을 써야 교차 사이트 요청에서 함께 전송된다.
        CookieCsrfTokenRepository csrfRepository = CookieCsrfTokenRepository.withHttpOnlyFalse();
        csrfRepository.setCookieCustomizer(cookie -> cookie.sameSite(sameSite).secure(secureCookie));
        var signup = PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/auth/signup");
        var socialSignup = PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/auth/social-signup");
        var nicknameAvailability = PathPatternRequestMatcher.withDefaults()
                .matcher(HttpMethod.GET, "/api/auth/nickname-availability");
        var loginIdAvailability = PathPatternRequestMatcher.withDefaults()
                .matcher(HttpMethod.GET, "/api/auth/login-id-availability");
        var sendEmailCode = PathPatternRequestMatcher.withDefaults()
                .matcher(HttpMethod.POST, "/api/auth/email-verifications");
        var confirmEmailCode = PathPatternRequestMatcher.withDefaults()
                .matcher(HttpMethod.POST, "/api/auth/email-verifications/confirm");
        var provinces = PathPatternRequestMatcher.withDefaults()
                .matcher(HttpMethod.GET, "/api/regions/provinces");
        var districts = PathPatternRequestMatcher.withDefaults()
                .matcher(HttpMethod.GET, "/api/regions/districts");
        var login = PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/auth/login");
        var me = PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/api/auth/me");
        var logout = PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/auth/logout");
        var csrfToken = PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/api/auth/csrf");
        return http
                .cors(cors -> cors.configurationSource(corsConfigurationSource))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.GET, "/api/v1/auth/oauth/kakao/start",
                                "/api/v1/auth/oauth/kakao/callback", "/api/v1/auth/oauth/naver/start",
                                "/api/v1/auth/oauth/naver/callback", "/api/v1/auth/oauth/google/start",
                                "/api/v1/auth/oauth/google/callback").permitAll()
                        .requestMatchers(signup, socialSignup, nicknameAvailability, loginIdAvailability, sendEmailCode,
                                confirmEmailCode, provinces, districts, login, me, logout, csrfToken)
                        .permitAll()
                        // 약국 관리 API에는 약국 담당자 역할을 요구한다. 개별 자원 소속 검사는 해당 API에서 수행한다.
                        .requestMatchers("/api/staff/**").hasRole("PHARMACY_STAFF")
                        .requestMatchers(HttpMethod.POST, "/api/pickup-reservations/**")
                        .hasAnyRole("CONSUMER", "PHARMACY_STAFF")
                        // 제휴 승인·반려는 관리자 계정만 수행한다.
                        .requestMatchers("/api/admin/**").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.POST, "/api/v1/drugs/interaction-checks").hasRole("CONSUMER")
                        // 상담방 생성・조회, 메시지 접수, 답변 구독에는 모두 소비자 역할이 필요하다.
                        // 각 상담방이 로그인한 소비자의 소유인지는 서비스에서 별도로 검사한다.
                        .requestMatchers(
                                "/api/v1/ai/conversations",
                                "/api/v1/ai/conversations/*",
                                "/api/v1/ai/conversations/*/title",
                                "/api/v1/ai/conversations/*/messages",
                                "/api/v1/ai/conversations/*/events"
                            )
                        .hasRole("CONSUMER")
                        .requestMatchers("/ws/pickup-chat", "/api/chat-rooms", "/api/chat-rooms/**",
                                "/api/reservations/*/chat-room").hasAnyRole("CONSUMER", "PHARMACY_STAFF")
                        .anyRequest().authenticated())
                .addFilterBefore(new SessionAuthenticationFilter(sessions), UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(new PickupAccessLogFilter(), CsrfFilter.class)
                // 소셜 가입은 폼에 발급한 세션별 일회용 헤더를 별도로 검증한다.
                .csrf(csrf -> csrf.csrfTokenRepository(csrfRepository)
                        .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler())
                        .ignoringRequestMatchers(signup, socialSignup, sendEmailCode, confirmEmailCode, login))
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, failure) -> {
                            ErrorCode code = request.getAttribute(SessionAuthenticationFilter.SESSION_ERROR_ATTRIBUTE)
                                    == ErrorCode.SESSION_EXPIRED ? ErrorCode.SESSION_EXPIRED : ErrorCode.UNAUTHENTICATED;
                            response.setStatus(HttpStatus.UNAUTHORIZED.value());
                            response.setContentType("application/json;charset=UTF-8");
                            // 기존 세션 만료·미인증 코드 구분을 유지하면서 공통 오류 형식으로 직렬화한다.
                            objectMapper.writeValue(response.getWriter(),
                                    ApiResponse.failure(code.getCode(), code.getMessage()));
                        })
                        .accessDeniedHandler((request, response, failure) -> {
                            if (request.getRequestURI().startsWith("/api/pickup-reservations/")) {
                                var authentication = SecurityContextHolder.getContext().getAuthentication();
                                log.warn("Pickup payment access denied: path={}, role={}, reason={}",
                                        request.getRequestURI(),
                                        authentication == null ? "NONE" : authentication.getAuthorities(),
                                        failure.getClass().getSimpleName());
                            }
                            response.setStatus(HttpStatus.FORBIDDEN.value());
                            response.setContentType("application/json;charset=UTF-8");
                            // 관리자 경로는 일반 권한 오류와 구별할 수 있는 코드를 전달한다.
                            ErrorCode code = request.getRequestURI().startsWith("/api/admin/")
                                    ? ErrorCode.ADMIN_ACCESS_DENIED
                                    : request.getRequestURI().startsWith("/api/staff/pickup-reservations")
                                            ? ErrorCode.RESERVATION_ACCESS_DENIED : ErrorCode.FORBIDDEN;
                            objectMapper.writeValue(response.getWriter(),
                                    ApiResponse.failure(code.getCode(), code.getMessage()));
                        }))
                .build();
    }

    private static final class PickupAccessLogFilter extends OncePerRequestFilter {
        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws ServletException, IOException {
            chain.doFilter(request, response);
            if (response.getStatus() == 403 && request.getRequestURI().startsWith("/api/pickup-reservations/")) {
                boolean sessionCookiePresent = request.getCookies() != null && Arrays.stream(request.getCookies())
                        .anyMatch(cookie -> "IYAGI_SESSION".equals(cookie.getName()));
                log.warn("Pickup payment request rejected with 403: path={}, sessionCookiePresent={}, csrfHeaderPresent={}",
                        request.getRequestURI(), sessionCookiePresent, request.getHeader("X-XSRF-TOKEN") != null);
            }
        }
    }

    /** 허용된 프론트 주소에만 쿠키를 포함한 교차 출처 요청을 허용한다. */
    @Bean
    CorsConfigurationSource corsConfigurationSource(
            @Value("${app.cors.allowed-origins:http://localhost:5173}") String allowedOrigins) {
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOrigins(Arrays.stream(allowedOrigins.split(",")).map(String::trim).toList());
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("*"));
        config.setAllowCredentials(true);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", config);
        return source;
    }

    /** 가입과 이후 로그인에서 공통으로 사용할 BCrypt 비밀번호 인코더다. */
    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
