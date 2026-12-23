package com.iyagi.iyagipharmacy_back.domain.auth.service;

import com.iyagi.iyagipharmacy_back.domain.auth.entity.SignupEmailVerification;
import com.iyagi.iyagipharmacy_back.domain.auth.repository.SignupEmailVerificationRepository;
import com.iyagi.iyagipharmacy_back.domain.user.repository.UserRepository;
import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import com.iyagi.iyagipharmacy_back.global.exception.ErrorCode;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 가입 이메일의 코드 발송, 소유 확인, 가입 증명 사용을 처리한다. */
@Service
public class SignupEmailVerificationService {

    public static final Duration CODE_LIFETIME = Duration.ofMinutes(10);
    public static final Duration RESEND_DELAY = Duration.ofMinutes(1);
    private static final Duration SEND_WINDOW = Duration.ofHours(1);
    private static final Duration TOKEN_LIFETIME = Duration.ofMinutes(20);
    private static final int MAX_SENDS_PER_EMAIL = 5;
    private static final int MAX_CODE_ATTEMPTS = 5;
    private static final int MAX_SENDS_PER_IP = 30;
    private static final int MAX_TRACKED_ADDRESSES = 10_000;

    private final SignupEmailVerificationRepository verifications;
    private final SignupEmailProofs proofs;
    private final SignupMailSender mailSender;
    private final UserRepository users;

    // 한 서버에서 서로 다른 이메일로 반복 발송하는 요청도 제한한다.
    private Instant ipWindow = Instant.EPOCH;
    private final Map<String, Integer> sendsByIp = new HashMap<>();

    public SignupEmailVerificationService(SignupEmailVerificationRepository verifications, SignupEmailProofs proofs,
                                          SignupMailSender mailSender, UserRepository users) {
        this.verifications = verifications;
        this.proofs = proofs;
        this.mailSender = mailSender;
        this.users = users;
    }

    /** 모든 이메일에 같은 방식으로 발송하며 가입 여부를 응답에 드러내지 않는다. */
    @Transactional
    public void sendCode(String input, String remoteAddress) {
        Instant now = Instant.now();
        countSendRequest(remoteAddress, now);
        String email = normalizeEmail(input);
        try {
            var verification = verifications.lockByEmail(email)
                    .orElseGet(() -> new SignupEmailVerification(email));
            if (!verification.canSend(now, RESEND_DELAY, SEND_WINDOW, MAX_SENDS_PER_EMAIL)) {
                throw new BusinessException(ErrorCode.EMAIL_VERIFICATION_RATE_LIMITED);
            }
            String code = proofs.newCode();
            verification.issueCode(proofs.hashCode(email, code), now, CODE_LIFETIME, SEND_WINDOW);
            // 입력한 이메일에 대해 동시 발송이 겹치면 DB 저장을 먼저 확인하고 하나만 보낸다.
            verifications.saveAndFlush(verification);
            mailSender.sendCode(email, code);
        } catch (DataIntegrityViolationException | PessimisticLockingFailureException exception) {
            throw new BusinessException(ErrorCode.EMAIL_VERIFICATION_RATE_LIMITED);
        }
    }

    /** 잘못된 코드로 응답하더라도 실패 횟수는 반영한다. */
    @Transactional(noRollbackFor = BusinessException.class)
    public String confirmCode(String input, String code) {
        String email = normalizeEmail(input);
        var verification = verifications.lockByEmail(email)
                .orElseThrow(() -> new BusinessException(ErrorCode.INVALID_EMAIL_CODE));
        Instant now = Instant.now();
        String expected = verification.activeCodeHash(now, MAX_CODE_ATTEMPTS);
        if (expected == null) {
            throw new BusinessException(ErrorCode.INVALID_EMAIL_CODE);
        }
        if (!proofs.matches(expected, proofs.hashCode(email, code))) {
            verification.recordFailedAttempt();
            throw new BusinessException(ErrorCode.INVALID_EMAIL_CODE);
        }

        verification.clearCode();
        // 메일 소유를 확인한 사용자에게만 이미 가입된 주소인지 알려준다.
        if (users.existsByEmail(email)) {
            throw new BusinessException(ErrorCode.SIGNUP_DUPLICATE_EMAIL);
        }
        String token = proofs.newToken();
        verification.issueToken(proofs.hashToken(email, token), now.plus(TOKEN_LIFETIME));
        return token;
    }

    /** 계정 저장과 같은 트랜잭션에서 토큰을 소비해 저장이 실패하면 함께 되돌린다. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void consumeToken(String email, String token) {
        var verification = verifications.lockByEmail(email)
                .orElseThrow(() -> new BusinessException(ErrorCode.INVALID_EMAIL_VERIFICATION_TOKEN));
        if (!proofs.matches(verification.activeTokenHash(Instant.now()), proofs.hashToken(email, token))) {
            throw new BusinessException(ErrorCode.INVALID_EMAIL_VERIFICATION_TOKEN);
        }
        verification.consumeToken();
    }

    /** 코드 발송, 확인, 최종 가입이 같은 이메일을 사용하도록 정규화한다. */
    public static String normalizeEmail(String email) {
        String normalized = email.strip().toLowerCase(Locale.ROOT);
        if (normalized.length() > 254) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }
        return normalized;
    }

    private synchronized void countSendRequest(String remoteAddress, Instant now) {
        Instant hour = now.truncatedTo(ChronoUnit.HOURS);
        if (!hour.equals(ipWindow)) {
            sendsByIp.clear();
            ipWindow = hour;
        }
        int count = sendsByIp.getOrDefault(remoteAddress, 0);
        if (count >= MAX_SENDS_PER_IP || (count == 0 && sendsByIp.size() >= MAX_TRACKED_ADDRESSES)) {
            throw new BusinessException(ErrorCode.EMAIL_VERIFICATION_RATE_LIMITED);
        }
        sendsByIp.put(remoteAddress, count + 1);
    }
}
