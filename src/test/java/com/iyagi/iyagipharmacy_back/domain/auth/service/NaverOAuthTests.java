package com.iyagi.iyagipharmacy_back.domain.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

import com.iyagi.iyagipharmacy_back.domain.auth.controller.OAuthController;
import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

class NaverOAuthTests {
    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final NaverOAuthClient naver = new NaverOAuthClient("app", "https://app.test/callback", "secret", builder.build());

    @Test
    void requestsReauthenticationAndKeepsProfileIdAsString() {
        var uri = naver.authorizationUri("one-time");
        var query = UriComponentsBuilder.fromUri(uri).build().getQueryParams();
        assertThat(uri.getHost()).isEqualTo("nid.naver.com");
        assertThat(query.getFirst("auth_type")).isEqualTo("reauthenticate");
        assertThat(query.getFirst("state")).isEqualTo("one-time");
        server.expect(requestTo("https://nid.naver.com/oauth2.0/token")).andExpect(method(HttpMethod.POST))
                .andExpect(content().string("grant_type=authorization_code&client_id=app&state=one-time&code=abc&client_secret=secret"))
                .andRespond(withSuccess("{\"access_token\":\"token\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://openapi.naver.com/v1/nid/me")).andExpect(header("Authorization", "Bearer token"))
                .andRespond(withSuccess("{\"resultcode\":\"00\",\"response\":{\"id\":\"00ab-C_9\"}}", MediaType.APPLICATION_JSON));
        assertThat(naver.fetchSubject("abc", "one-time")).isEqualTo("00ab-C_9");
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"resultcode\":\"024\",\"response\":{\"id\":\"unused\"}}", "{\"resultcode\":\"00\",\"response\":{}}"})
    void rejectsInvalidProfile(String profile) {
        server.expect(requestTo("https://nid.naver.com/oauth2.0/token"))
                .andRespond(withSuccess("{\"access_token\":\"token\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://openapi.naver.com/v1/nid/me"))
                .andRespond(withSuccess(profile, MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> naver.fetchSubject("abc", "state")).isInstanceOf(BusinessException.class);
        server.verify();
    }

    @Test
    void rejectsWrongProviderWrongStateCancellationAndReplay() {
        var controller = new OAuthController(mock(), naver, mock(), mock(), mock(), mock());
        var session = new MockHttpSession();
        var location = controller.start("naver", session, null).getHeaders().getLocation();
        String state = UriComponentsBuilder.fromUri(location).build().getQueryParams().getFirst("state");
        assertThatThrownBy(() -> controller.callback("kakao", session, state, "abc", null)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> controller.callback("naver", session, "wrong", "abc", null)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> controller.callback("naver", session, state, null, "access_denied")).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> controller.callback("naver", session, state, "abc", null)).isInstanceOf(BusinessException.class);
        server.verify();
    }
}
