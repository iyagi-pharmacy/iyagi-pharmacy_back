package com.iyagi.iyagipharmacy_back.global.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;

/** 공개 가입 경로와 인증이 필요한 경로를 구분하는 보안 설정이다. */
@Configuration
public class SecurityConfig {

    /** 회원가입과 닉네임 확인을 비로그인으로 허용하고 나머지 요청은 인증을 요구한다. */
    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http) {
        var signup = PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/auth/signup");
        var nicknameAvailability = PathPatternRequestMatcher.withDefaults()
                .matcher(HttpMethod.GET, "/api/auth/nickname-availability");
        return http
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(signup, nicknameAvailability).permitAll()
                        .anyRequest().authenticated())
                // 가입은 기존 세션과 독립적으로 새 계정을 만드는 요청이므로 이 경로만 CSRF 검사에서 제외한다.
                .csrf(csrf -> csrf.ignoringRequestMatchers(signup))
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
                .build();
    }

    /** 가입과 이후 로그인에서 공통으로 사용할 BCrypt 비밀번호 인코더다. */
    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
