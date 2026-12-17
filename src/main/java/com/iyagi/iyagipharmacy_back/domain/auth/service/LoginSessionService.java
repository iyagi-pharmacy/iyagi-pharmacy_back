package com.iyagi.iyagipharmacy_back.domain.auth.service;

import com.iyagi.iyagipharmacy_back.domain.user.entity.User;
import com.iyagi.iyagipharmacy_back.domain.user.entity.UserSession;
import com.iyagi.iyagipharmacy_back.domain.user.repository.UserRepository;
import com.iyagi.iyagipharmacy_back.domain.user.repository.UserSessionRepository;
import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import com.iyagi.iyagipharmacy_back.global.exception.ErrorCode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Locale;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 비밀번호 확인과 서버 세션의 발급·조회·철회를 한 곳에서 처리한다. */
@Service
public class LoginSessionService {
    public static final Duration NORMAL_DURATION = Duration.ofHours(8);
    public static final Duration AUTO_DURATION = Duration.ofDays(14);
    private final UserRepository users;
    private final UserSessionRepository sessions;
    private final PasswordEncoder passwords;
    private final SecureRandom random = new SecureRandom();

    public LoginSessionService(UserRepository users, UserSessionRepository sessions, PasswordEncoder passwords) {
        this.users = users;
        this.sessions = sessions;
        this.passwords = passwords;
    }

    /** 계정 존재 여부를 구분하지 않는 오류를 사용하고, 원본 토큰은 DB에 저장하지 않는다. */
    @Transactional
    public IssuedSession login(String loginId, String password, boolean autoLogin) {
        String normalized = loginId.strip().toLowerCase(Locale.ROOT);
        User user = users.findByLoginId(normalized).orElse(null);
        if (user == null || user.getPasswordHash() == null || !passwords.matches(password, user.getPasswordHash())) {
            throw new BusinessException(ErrorCode.INVALID_CREDENTIALS);
        }
        return issue(user, autoLogin ? AUTO_DURATION : NORMAL_DURATION);
    }

    /** 소셜 계정 연결을 확인한 회원에게 기본 로그인과 같은 기간의 이약이 세션을 발급한다. */
    @Transactional
    public IssuedSession loginLinkedMember(long userId) {
        User user = users.findById(userId).orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHENTICATED));
        return issue(user, NORMAL_DURATION);
    }

    private IssuedSession issue(User user, Duration duration) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        sessions.save(new UserSession(user, hash(token), Instant.now().plus(duration)));
        return new IssuedSession(user, token, duration);
    }

    /** 쿠키가 없거나 유효하지 않은 경우와 만료·철회된 경우를 구분한다. */
    @Transactional(readOnly = true)
    public User currentUser(String token) {
        if (token == null || token.isBlank()) {
            throw new BusinessException(ErrorCode.UNAUTHENTICATED);
        }
        UserSession session = sessions.findByTokenHash(hash(token))
                .orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHENTICATED));
        if (session.getRevokedAt() != null || !session.getExpiresAt().isAfter(Instant.now())) {
            throw new BusinessException(ErrorCode.SESSION_EXPIRED);
        }
        return session.getUser();
    }

    /** 반복 호출해도 이미 종료된 세션에는 추가 변경을 가하지 않는다. */
    @Transactional
    public void logout(String token) {
        if (token == null || token.isBlank()) return;
        sessions.findByTokenHash(hash(token)).ifPresent(session -> {
            if (session.getRevokedAt() == null) session.revoke(Instant.now());
        });
    }

    private byte[] hash(String token) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    public record IssuedSession(User user, String token, Duration duration) { }
}
