package com.iyagi.iyagipharmacy_back.domain.auth.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Duration;
import java.time.Instant;

/** 이메일별 인증 코드, 발송 제한, 가입 증명의 수명과 사용 여부를 보관한다. */
@Entity
@Table(name = "signup_email_verifications")
public class SignupEmailVerification {

    @Id
    @Column(length = 254)
    private String email;

    @Column(length = 64)
    private String codeHash;
    private Instant codeExpiresAt;
    private int failedAttempts;
    private Instant lastSentAt;
    private Instant sendWindowStartedAt;
    private int sendsInWindow;

    @Column(length = 64)
    private String tokenHash;
    private Instant tokenExpiresAt;

    // JPA가 기존 인증 기록을 복원할 때 사용한다.
    protected SignupEmailVerification() {
    }

    public SignupEmailVerification(String email) {
        this.email = email;
    }

    /** 재발송 대기 시간과 이메일별 시간당 발송 횟수를 확인한다. */
    public boolean canSend(Instant now, Duration cooldown, Duration window, int maxSends) {
        return (lastSentAt == null || !now.isBefore(lastSentAt.plus(cooldown)))
                && (sendWindowStartedAt == null || !now.isBefore(sendWindowStartedAt.plus(window))
                || sendsInWindow < maxSends);
    }

    /** 새 코드를 발급하고 이전 코드와 이전 코드의 실패 횟수를 교체한다. */
    public void issueCode(String hash, Instant now, Duration lifetime, Duration window) {
        if (sendWindowStartedAt == null || !now.isBefore(sendWindowStartedAt.plus(window))) {
            sendWindowStartedAt = now;
            sendsInWindow = 0;
        }
        sendsInWindow++;
        lastSentAt = now;
        codeHash = hash;
        codeExpiresAt = now.plus(lifetime);
        failedAttempts = 0;
    }

    /** 유효 기간과 확인 횟수 제한을 만족할 때만 코드 해시를 반환한다. */
    public String activeCodeHash(Instant now, int maxAttempts) {
        return codeHash != null && now.isBefore(codeExpiresAt) && failedAttempts < maxAttempts ? codeHash : null;
    }

    public void recordFailedAttempt() {
        failedAttempts++;
    }

    /** 한 번 확인된 코드의 재사용을 막는다. */
    public void clearCode() {
        codeHash = null;
        codeExpiresAt = null;
    }

    /** 확인된 이메일에 대해 짧게 사용할 수 있는 가입 증명을 저장한다. */
    public void issueToken(String hash, Instant expiresAt) {
        tokenHash = hash;
        tokenExpiresAt = expiresAt;
    }

    /** 유효한 가입 증명을 검증할 때만 해시를 돌려준다. */
    public String activeTokenHash(Instant now) {
        return tokenHash != null && now.isBefore(tokenExpiresAt) ? tokenHash : null;
    }

    /** 계정 생성 트랜잭션에서 가입 증명을 사용 처리한다. */
    public void consumeToken() {
        tokenHash = null;
        tokenExpiresAt = null;
    }
}
