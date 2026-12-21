package com.iyagi.iyagipharmacy_back.domain.reservation;

import static org.assertj.core.api.Assertions.assertThat;

import com.iyagi.iyagipharmacy_back.domain.reservation.PickupPaymentGateway.RefundResult;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpResponse;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

class PickupPaymentGatewayTests {
    private static final String CANCELLED = """
            {"tid":"tid","cid":"TC0ONETIME","partner_order_id":"order","status":"CANCEL_PAYMENT",
             "amount":{"total":5000},"canceled_amount":{"total":5000},"cancel_available_amount":{"total":0}}
            """;

    private PickupPaymentGateway gateway(String action, String response, HttpStatus status) {
        return new PickupPaymentGateway(RestClient.builder().requestInterceptor((request, body, execution) -> {
            assertThat(request.getURI().getPath()).isEqualTo("/online/v1/payment/" + action);
            assertThat(request.getHeaders().getFirst("Authorization")).isEqualTo("SECRET_KEY test");
            var json = JsonMapper.shared().readTree(body);
            assertThat(json.path("tid").asText()).isEqualTo("tid");
            assertThat(json.path("cid").asText()).isEqualTo("TC0ONETIME");
            if (action.equals("cancel")) {
                assertThat(json.path("cancel_amount").asInt()).isEqualTo(5000);
                assertThat(json.path("cancel_tax_free_amount").asInt(-1)).isZero();
            }
            var result = new MockClientHttpResponse(response.getBytes(StandardCharsets.UTF_8), status);
            result.getHeaders().setContentType(MediaType.APPLICATION_JSON);
            return result;
        }), "test");
    }

    @Test
    void onlyVerifiedFullCancellationCompletesRefund() {
        var cancel = gateway("cancel", CANCELLED, HttpStatus.OK);
        assertThat(cancel.cancelKakao("tid", "order", 5000)).isEqualTo(RefundResult.COMPLETED);
        assertThat(cancel.cancelKakao("tid", "other", 5000)).isEqualTo(RefundResult.UNKNOWN);
        var lookup = gateway("order", CANCELLED.replace("CANCEL_PAYMENT", "PART_CANCEL_PAYMENT"), HttpStatus.OK);
        assertThat(lookup.lookupKakao("tid", "order", 5000)).isEqualTo(RefundResult.UNKNOWN);
        assertThat(gateway("order", CANCELLED, HttpStatus.OK).lookupKakao("tid", "order", 5000))
                .isEqualTo(RefundResult.COMPLETED);
    }

    @Test
    void distinguishesRejectionFromTransientFailure() {
        assertThat(gateway("cancel", "{}", HttpStatus.BAD_REQUEST).cancelKakao("tid", "order", 5000))
                .isEqualTo(RefundResult.DENIED);
        assertThat(gateway("cancel", "{}", HttpStatus.BAD_GATEWAY).cancelKakao("tid", "order", 5000))
                .isEqualTo(RefundResult.UNKNOWN);
    }
}
