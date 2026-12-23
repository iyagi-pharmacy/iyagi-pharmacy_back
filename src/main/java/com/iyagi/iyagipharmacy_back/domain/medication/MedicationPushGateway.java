package com.iyagi.iyagipharmacy_back.domain.medication;

import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import com.iyagi.iyagipharmacy_back.global.exception.ErrorCode;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.GeneralSecurityException;
import java.security.Security;
import java.time.Duration;
import nl.martijndwars.webpush.AbstractPushService;
import nl.martijndwars.webpush.Encoding;
import nl.martijndwars.webpush.Notification;
import nl.martijndwars.webpush.Utils;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.jose4j.lang.JoseException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
public class MedicationPushGateway {
    private static final Logger log = LoggerFactory.getLogger(MedicationPushGateway.class);
    private final String publicKey;
    private final PushRequestFactory requests;
    private final ObjectMapper json;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    public MedicationPushGateway(ObjectMapper json,
            @Value("${app.web-push.vapid-public-key}") String publicKey,
            @Value("${app.web-push.vapid-private-key}") String privateKey,
            @Value("${app.web-push.vapid-subject}") String subject) {
        this.json = json;
        this.publicKey = publicKey.strip();
        this.requests = configure(this.publicKey, privateKey.strip(), subject.strip());
    }

    boolean configured() {
        return requests != null;
    }

    public String publicKey() {
        if (!configured()) throw new BusinessException(ErrorCode.WEB_PUSH_UNAVAILABLE);
        return publicKey;
    }

    void validateBrowserKey(String key) {
        publicKey();
        try {
            Utils.loadPublicKey(key);
        } catch (IllegalArgumentException | GeneralSecurityException exception) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }
    }

    PushResult send(String endpoint, String p256dh, String auth, Payload payload) {
        publicKey();
        try {
            var target = MedicationPushSubscriptionService.pushEndpoint(endpoint);
            var notification = new Notification(endpoint, p256dh, auth, json.writeValueAsBytes(payload), 60);
            var request = requests.encode(notification);
            var builder = HttpRequest.newBuilder(target).timeout(Duration.ofSeconds(8))
                    .POST(HttpRequest.BodyPublishers.ofByteArray(request.getBody()));
            request.getHeaders().forEach(builder::header);
            int status = http.send(builder.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
            if (status == 404 || status == 410) return PushResult.EXPIRED;
            if (status >= 200 && status < 300) return PushResult.ACCEPTED;
            log.warn("Web Push provider rejected a request with status {}", status);
            return status == 408 || status == 429 || status >= 500 ? PushResult.RETRYABLE : PushResult.REJECTED;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return PushResult.RETRYABLE;
        } catch (IOException exception) {
            log.warn("Web Push transport failed ({})", exception.getClass().getSimpleName());
            return PushResult.RETRYABLE;
        } catch (GeneralSecurityException | JoseException | IllegalArgumentException exception) {
            log.warn("Could not prepare Web Push request ({})", exception.getClass().getSimpleName());
            return PushResult.REJECTED;
        }
    }

    private PushRequestFactory configure(String publicKey, String privateKey, String subject) {
        if (publicKey.isBlank() && privateKey.isBlank() && subject.isBlank()) return null;
        if (publicKey.isBlank() || privateKey.isBlank() || !validSubject(subject)) {
            log.warn("Web Push configuration is incomplete or invalid");
            return null;
        }
        try {
            Security.addProvider(new BouncyCastleProvider());
            var factory = new PushRequestFactory(publicKey, privateKey, subject);
            if (Utils.verifyKeyPair(factory.getPrivateKey(), factory.getPublicKey())) return factory;
        } catch (IllegalArgumentException | GeneralSecurityException exception) {
            log.warn("Could not load Web Push server keys ({})", exception.getClass().getSimpleName());
            return null;
        }
        log.warn("Web Push server keys do not match");
        return null;
    }

    private boolean validSubject(String subject) {
        if (subject.matches("mailto:[^\\s@]+@[^\\s@]+")) return true;
        try {
            URI uri = URI.create(subject);
            return "https".equals(uri.getScheme()) && uri.getHost() != null && uri.getUserInfo() == null;
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }

    enum PushResult { ACCEPTED, EXPIRED, RETRYABLE, REJECTED }

    record Payload(String title, String body, String url) { }

    private static final class PushRequestFactory extends AbstractPushService<PushRequestFactory> {
        private PushRequestFactory(String publicKey, String privateKey, String subject) throws GeneralSecurityException {
            super(publicKey, privateKey, subject);
        }

        private nl.martijndwars.webpush.HttpRequest encode(Notification notification)
                throws GeneralSecurityException, IOException, JoseException {
            return prepareRequest(notification, Encoding.AES128GCM);
        }
    }
}
