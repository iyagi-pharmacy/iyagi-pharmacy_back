package com.iyagi.iyagipharmacy_back.global.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import java.util.Arrays;
import java.util.List;

/** 공개 가입 경로와 인증이 필요한 경로를 구분하는 보안 설정이다. */
@Configuration
public class SecurityConfig {

    /** 회원가입과 가입 전 확인 API를 비로그인으로 허용한다. */
    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, CorsConfigurationSource corsConfigurationSource) {
        var signup = PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/auth/signup");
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
        return http
                .cors(cors -> cors.configurationSource(corsConfigurationSource))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(signup, nicknameAvailability, loginIdAvailability, sendEmailCode,
                                confirmEmailCode, provinces, districts)
                        .permitAll()
                        .anyRequest().authenticated())
                // 가입은 기존 세션과 독립적으로 새 계정을 만드는 요청이므로 이 경로만 CSRF 검사에서 제외한다.
                .csrf(csrf -> csrf.ignoringRequestMatchers(signup, sendEmailCode, confirmEmailCode))
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
                .build();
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
