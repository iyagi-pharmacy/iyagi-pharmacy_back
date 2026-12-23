package com.iyagi.iyagipharmacy_back.domain.auth.service;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** 인증코드와 가입 증명을 생성하고 저장할 검증값을 계산한다. */
@Component
class SignupEmailProofs {

    private final SecureRandom random = new SecureRandom();
    private final SecretKeySpec key;

    SignupEmailProofs(@Value("${EMAIL_VERIFICATION_HMAC_KEY:}") String configuredKey) {
        // 개발 환경에 공유 키가 없으면 현재 서버 실행 동안만 유효한 임시 키를 사용한다.
        byte[] bytes = configuredKey.isBlank() ? random.generateSeed(32) : configuredKey.getBytes(StandardCharsets.UTF_8);
        if (bytes.length < 32) {
            throw new IllegalArgumentException("EMAIL_VERIFICATION_HMAC_KEY must be at least 32 bytes");
        }
        key = new SecretKeySpec(bytes, "HmacSHA256");
    }

    String newCode() {
        return String.format(Locale.ROOT, "%06d", random.nextInt(1_000_000));
    }

    String newToken() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** 숫자 6자리 코드는 비밀키와 이메일을 포함한 HMAC으로 저장한다. */
    String hashCode(String email, String code) {
        return hash("code", email, code);
    }

    String hashToken(String email, String token) {
        return hash("token", email, token);
    }

    boolean matches(String expected, String actual) {
        return expected != null && MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.US_ASCII), actual.getBytes(StandardCharsets.US_ASCII));
    }

    private String hash(String type, String email, String value) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            return HexFormat.of().formatHex(mac.doFinal(
                    (type + "\0" + email + "\0" + value).getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Could not compute signup email proof", exception);
        }
    }
}
