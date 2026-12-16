package com.iyagi.iyagipharmacy_back.domain.auth.service;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

import com.iyagi.iyagipharmacy_back.domain.auth.controller.OAuthController;
import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

class KakaoOAuthTests {
    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final KakaoOAuthClient client = new KakaoOAuthClient("app", "https://app.test/callback", "secret", builder.build());
    private final OAuthController controller = new OAuthController(client);
    private final MockHttpSession session = new MockHttpSession();

    @Test
    void exchangesCodeAndAcceptsCallbackOnceForStartingBrowser() {
        var uri = controller.start(session).getHeaders().getLocation();
        assertThat(uri.getHost()).isEqualTo("kauth.kakao.com");
        String state = UriComponentsBuilder.fromUri(uri).build().getQueryParams().getFirst("state");
        assertThatThrownBy(() -> controller.callback(new MockHttpSession(), state, "abc", null))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> controller.callback(session, "wrong", "abc", null))
                .isInstanceOf(BusinessException.class);

        server.expect(requestTo("https://kauth.kakao.com/oauth/token")).andExpect(method(HttpMethod.POST))
                .andExpect(content().string("grant_type=authorization_code&client_id=app&redirect_uri=https%3A%2F%2Fapp.test%2Fcallback&code=abc&client_secret=secret"))
                .andRespond(withSuccess("{\"access_token\":\"token\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://kapi.kakao.com/v2/user/me")).andExpect(header("Authorization", "Bearer token"))
                .andRespond(withSuccess("{\"id\":123}", MediaType.APPLICATION_JSON));
        assertThat(controller.callback(session, state, "abc", null).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThatThrownBy(() -> controller.callback(session, state, "abc", null)).isInstanceOf(BusinessException.class);
        server.verify();
    }

    @Test
    void stopsWhenTokenExchangeFails() {
        server.expect(requestTo("https://kauth.kakao.com/oauth/token")).andRespond(withBadRequest());
        assertThatThrownBy(() -> client.fetchKakaoUserId("expired")).isInstanceOf(BusinessException.class);
        server.verify();
    }

    @Test
    void rejectsUserResponseWithoutId() {
        server.expect(requestTo("https://kauth.kakao.com/oauth/token"))
                .andRespond(withSuccess("{\"access_token\":\"token\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://kapi.kakao.com/v2/user/me"))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> client.fetchKakaoUserId("abc")).isInstanceOf(BusinessException.class);
        server.verify();
    }
}
