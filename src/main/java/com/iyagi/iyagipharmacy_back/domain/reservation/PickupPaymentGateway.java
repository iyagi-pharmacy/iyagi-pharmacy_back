package com.iyagi.iyagipharmacy_back.domain.reservation;

import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import com.iyagi.iyagipharmacy_back.global.exception.ErrorCode;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
public class PickupPaymentGateway {
    private static final Logger log = LoggerFactory.getLogger(PickupPaymentGateway.class);
    private final RestClient kakao;
    private final String kakaoSecret;

    public PickupPaymentGateway(RestClient.Builder builder,
            @Value("${app.payment.kakao-secret:}") String kakaoSecret) {
        this.kakaoSecret = kakaoSecret;
        var factory = new org.springframework.http.client.JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build());
        factory.setReadTimeout(Duration.ofSeconds(60));
        this.kakao = builder.clone().baseUrl("https://open-api.kakaopay.com").requestFactory(factory).build();
    }

    public KakaoReady readyKakao(String orderId, long userId, String successUrl, String failUrl) {
        if (kakaoSecret.isBlank()) {
            log.warn("Kakao Pay preparation unavailable: KAKAO_PAY_SECRET is not configured");
            throw new BusinessException(ErrorCode.PAYMENT_UNAVAILABLE);
        }
        try {
            JsonNode result = kakao.post().uri("/online/v1/payment/ready")
                    .header("Authorization", "SECRET_KEY " + kakaoSecret)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("cid", "TC0ONETIME", "partner_order_id", orderId,
                            "partner_user_id", Long.toString(userId), "item_name", "픽업 예약금",
                            "quantity", 1, "total_amount", 5000, "tax_free_amount", 0,
                            "approval_url", successUrl, "cancel_url", failUrl, "fail_url", failUrl))
                    .retrieve().body(JsonNode.class);
            if (result == null || result.path("tid").asText("").isBlank()
                    || result.path("next_redirect_pc_url").asText("").isBlank()) {
                log.warn("Kakao Pay preparation unavailable: response is missing a transaction ID or redirect URL");
                throw new BusinessException(ErrorCode.PAYMENT_UNAVAILABLE);
            }
            return new KakaoReady(result.path("tid").asText(), result.path("next_redirect_pc_url").asText());
        } catch (RestClientResponseException exception) {
            String errorCode = "unknown";
            String errorMessage = "unavailable";
            try {
                JsonNode error = JsonMapper.shared().readTree(exception.getResponseBodyAsString());
                errorCode = error.path("error_code").asText("unknown");
                errorMessage = error.path("error_message").asText("unavailable")
                        .replace('\n', ' ').replace('\r', ' ');
                if (errorMessage.length() > 300) errorMessage = errorMessage.substring(0, 300);
            } catch (RuntimeException ignored) {
                // External responses may not be JSON; never log an unparsed response body.
            }
            log.warn("Kakao Pay preparation rejected: httpStatus={}, errorCode={}, reason={}",
                    exception.getStatusCode().value(), errorCode, errorMessage);
            throw new BusinessException(ErrorCode.PAYMENT_UNAVAILABLE);
        } catch (org.springframework.web.client.RestClientException exception) {
            log.warn("Kakao Pay preparation unavailable: errorType={}", exception.getClass().getSimpleName());
            throw new BusinessException(ErrorCode.PAYMENT_UNAVAILABLE);
        }
    }

    public void confirmKakao(String tid, String orderId, long userId, String pgToken) {
        if (kakaoSecret.isBlank() || pgToken == null || pgToken.isBlank())
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        try {
            JsonNode result = kakao.post().uri("/online/v1/payment/approve")
                    .header("Authorization", "SECRET_KEY " + kakaoSecret)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("cid", "TC0ONETIME", "tid", tid, "partner_order_id", orderId,
                            "partner_user_id", Long.toString(userId), "pg_token", pgToken))
                    .retrieve().body(JsonNode.class);
            if (result == null || !orderId.equals(result.path("partner_order_id").asText())
                    || result.path("amount").path("total").asInt() != 5000)
                throw new BusinessException(ErrorCode.PAYMENT_VERIFICATION_FAILED);
        } catch (org.springframework.web.client.RestClientException exception) {
            throw new BusinessException(ErrorCode.PAYMENT_UNAVAILABLE);
        }
    }

    enum RefundResult { COMPLETED, AVAILABLE, UNKNOWN, DENIED }

    RefundResult cancelKakao(String tid, String orderId, int amount) {
        return refundRequest(tid, orderId, amount, true);
    }

    RefundResult lookupKakao(String tid, String orderId, int amount) {
        return refundRequest(tid, orderId, amount, false);
    }

    private RefundResult refundRequest(String tid, String orderId, int amount, boolean cancel) {
        if (kakaoSecret.isBlank()) return cancel ? RefundResult.DENIED : RefundResult.UNKNOWN;
        try {
            var body = cancel
                    ? Map.of("cid", "TC0ONETIME", "tid", tid, "cancel_amount", amount, "cancel_tax_free_amount", 0)
                    : Map.of("cid", "TC0ONETIME", "tid", tid);
            JsonNode result = kakao.post().uri(cancel ? "/online/v1/payment/cancel" : "/online/v1/payment/order")
                    .header("Authorization", "SECRET_KEY " + kakaoSecret)
                    .contentType(MediaType.APPLICATION_JSON).body(body).retrieve().body(JsonNode.class);
            if (result == null || !tid.equals(result.path("tid").asText(""))
                    || !orderId.equals(result.path("partner_order_id").asText(""))
                    || !"TC0ONETIME".equals(result.path("cid").asText(""))
                    || result.path("amount").path("total").asInt(-1) != amount)
                return RefundResult.UNKNOWN;
            String status = result.path("status").asText("");
            int available = result.path("cancel_available_amount").path("total").asInt(-1);
            if ("CANCEL_PAYMENT".equals(status) && available == 0
                    && result.path("canceled_amount").path("total").asInt(-1) == amount)
                return RefundResult.COMPLETED;
            if (!cancel && "SUCCESS_PAYMENT".equals(status) && available == amount)
                return RefundResult.AVAILABLE;
        } catch (RestClientResponseException error) {
            int code = error.getStatusCode().value();
            log.warn("Kakao refund request failed: cancel={}, status={}", cancel, code);
            if (cancel && code >= 400 && code < 500 && code != 408 && code != 429)
                return RefundResult.DENIED;
        } catch (org.springframework.web.client.RestClientException error) {
            log.warn("Kakao refund request unavailable: {}", error.getClass().getSimpleName());
        }
        return RefundResult.UNKNOWN;
    }

    public record KakaoReady(String tid, String redirectUrl) { }
}
