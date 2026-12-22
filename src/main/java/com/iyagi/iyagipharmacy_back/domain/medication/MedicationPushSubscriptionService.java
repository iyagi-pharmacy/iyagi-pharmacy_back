package com.iyagi.iyagipharmacy_back.domain.medication;

import com.iyagi.iyagipharmacy_back.domain.medication.MedicationPushGateway.Payload;
import com.iyagi.iyagipharmacy_back.domain.medication.MedicationPushGateway.PushResult;
import com.iyagi.iyagipharmacy_back.domain.user.entity.User;
import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import com.iyagi.iyagipharmacy_back.global.exception.ErrorCode;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.Locale;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MedicationPushSubscriptionService {
    private static final Payload TEST_PAYLOAD = new Payload("복약 알림 테스트", "테스트 알림입니다.", "/reminders");

    private final JdbcClient jdbc;
    private final MedicationPushGateway gateway;

    public MedicationPushSubscriptionService(JdbcClient jdbc, MedicationPushGateway gateway) {
        this.jdbc = jdbc;
        this.gateway = gateway;
    }

    @Transactional
    public SubscriptionView register(User owner, String endpoint, String p256dh, String auth) {
        pushEndpoint(endpoint);
        var keyBytes = decode(p256dh, 65);
        String browserKey = Base64.getUrlEncoder().withoutPadding().encodeToString(keyBytes);
        if (keyBytes[0] != 4) throw new BusinessException(ErrorCode.INVALID_INPUT);
        String browserAuth = Base64.getUrlEncoder().withoutPadding().encodeToString(decode(auth, 16));
        gateway.validateBrowserKey(browserKey);
        byte[] endpointHash = endpointHash(endpoint);

        // MySQL의 갱신 대입은 순서대로 처리되므로, 기존 소유자와 키를 비교한 뒤 덮어쓴다.
        jdbc.sql("""
                INSERT INTO web_push_subscriptions (user_id, endpoint, endpoint_hash, p256dh, auth)
                VALUES (:ownerId, :endpoint, :endpointHash, :p256dh, :auth)
                ON DUPLICATE KEY UPDATE
                    subscription_version = subscription_version + CASE
                        WHEN user_id <> :ownerId OR p256dh <> :p256dh OR auth <> :auth OR is_active = FALSE
                        THEN 1 ELSE 0 END,
                    user_id = :ownerId, p256dh = :p256dh, auth = :auth, is_active = TRUE
                """)
                .param("ownerId", owner.getId()).param("endpoint", endpoint).param("endpointHash", endpointHash)
                .param("p256dh", browserKey).param("auth", browserAuth).update();
        return jdbc.sql("""
                SELECT id, is_active FROM web_push_subscriptions WHERE endpoint_hash = :endpointHash
                """).param("endpointHash", endpointHash)
                .query((rs, row) -> new SubscriptionView(rs.getLong("id"), rs.getBoolean("is_active"))).single();
    }

    @Transactional
    public void unregister(User owner, long subscriptionId) {
        var subscription = lockOwned(owner, subscriptionId);
        if (subscription.active()) deactivate(subscriptionId);
    }

    @Transactional
    public PushResult test(User owner, long subscriptionId) {
        var subscription = lockOwned(owner, subscriptionId);
        if (!subscription.active()) throw new BusinessException(ErrorCode.WEB_PUSH_SUBSCRIPTION_NOT_FOUND);
        // 발송 동안 같은 행을 잠가 계정 재등록·해제와 테스트 발송이 겹치지 않게 한다.
        var result = gateway.send(subscription.endpoint(), subscription.p256dh(), subscription.auth(), TEST_PAYLOAD);
        if (result == PushResult.EXPIRED) deactivate(subscriptionId);
        if (result == PushResult.REJECTED || result == PushResult.RETRYABLE) {
            throw new BusinessException(ErrorCode.WEB_PUSH_SEND_FAILED);
        }
        return result;
    }

    private Subscription lockOwned(User owner, long subscriptionId) {
        return jdbc.sql("""
                SELECT endpoint, p256dh, auth, is_active FROM web_push_subscriptions
                WHERE id = :id AND user_id = :ownerId FOR UPDATE
                """).param("id", subscriptionId).param("ownerId", owner.getId())
                .query((rs, row) -> new Subscription(rs.getString("endpoint"), rs.getString("p256dh"),
                        rs.getString("auth"), rs.getBoolean("is_active")))
                .optional().orElseThrow(() -> new BusinessException(ErrorCode.WEB_PUSH_SUBSCRIPTION_NOT_FOUND));
    }

    void deactivate(long subscriptionId) {
        jdbc.sql("""
                UPDATE web_push_subscriptions
                SET is_active = FALSE, subscription_version = subscription_version + 1 WHERE id = :id
                """).param("id", subscriptionId).update();
    }

    static URI pushEndpoint(String endpoint) {
        try {
            URI uri = URI.create(endpoint);
            String host = uri.getHost();
            if ("https".equals(uri.getScheme()) && host != null && uri.getRawUserInfo() == null
                    && uri.getRawFragment() == null && uri.getPort() == -1
                    && uri.getRawPath() != null && uri.getRawPath().length() > 1) {
                host = host.toLowerCase(Locale.ROOT);
                if (host.equals("fcm.googleapis.com") || host.equals("updates.push.services.mozilla.com")
                        || host.equals("web.push.apple.com") || host.endsWith(".push.apple.com")
                        || host.endsWith(".notify.windows.com") || host.endsWith(".wns.windows.com")) {
                    return uri;
                }
            }
        } catch (IllegalArgumentException ignored) {
            // 잘못된 URI와 지원되지 않는 브라우저 푸시 주소를 같은 입력 오류로 응답한다.
        }
        throw new BusinessException(ErrorCode.INVALID_INPUT);
    }

    private byte[] decode(String value, int expectedBytes) {
        try {
            byte[] decoded = Base64.getUrlDecoder().decode(value);
            if (decoded.length == expectedBytes) return decoded;
        } catch (IllegalArgumentException ignored) {
            // 키 원문은 오류 응답이나 로그에 포함하지 않는다.
        }
        throw new BusinessException(ErrorCode.INVALID_INPUT);
    }

    private byte[] endpointHash(String endpoint) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(endpoint.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable", exception);
        }
    }

    private record Subscription(String endpoint, String p256dh, String auth, boolean active) { }

    public record SubscriptionView(long subscriptionId, boolean active) { }
}
