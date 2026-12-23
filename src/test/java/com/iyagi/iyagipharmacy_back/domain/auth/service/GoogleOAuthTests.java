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

class GoogleOAuthTests {
    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final GoogleOAuthClient google = new GoogleOAuthClient("app", "https://app.test/callback", "secret", builder.build());

    @Test
    void requestsAccountSelectionAndReadsSubject() {
        var uri = google.authorizationUri("one-time");
        var query = UriComponentsBuilder.fromUri(uri).build().getQueryParams();
        assertThat(uri.getHost()).isEqualTo("accounts.google.com");
        assertThat(query.getFirst("prompt")).isEqualTo("select_account");
        assertThat(query.getFirst("state")).isEqualTo("one-time");
        server.expect(requestTo("https://oauth2.googleapis.com/token")).andExpect(method(HttpMethod.POST))
                .andExpect(content().string("grant_type=authorization_code&client_id=app&redirect_uri=https%3A%2F%2Fapp.test%2Fcallback&code=abc&client_secret=secret"))
                .andRespond(withSuccess("{\"access_token\":\"token\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://openidconnect.googleapis.com/v1/userinfo")).andExpect(header("Authorization", "Bearer token"))
                .andRespond(withSuccess("{\"sub\":\"00ab-C_9\",\"email\":\"unused@example.test\"}", MediaType.APPLICATION_JSON));
        assertThat(google.fetchSubject("abc")).isEqualTo("00ab-C_9");
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"email\":\"unused@example.test\"}", "{\"sub\":\"\"}"})
    void rejectsInvalidProfile(String profile) {
        server.expect(requestTo("https://oauth2.googleapis.com/token"))
                .andRespond(withSuccess("{\"access_token\":\"token\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://openidconnect.googleapis.com/v1/userinfo"))
                .andRespond(withSuccess(profile, MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> google.fetchSubject("abc")).isInstanceOf(BusinessException.class);
        server.verify();
    }

    @Test
    void rejectsWrongProviderWrongStateCancellationAndReplay() {
        var controller = new OAuthController(mock(), mock(), google, mock(), mock(), mock());
        var session = new MockHttpSession();
        var location = controller.start("google", session, null).getHeaders().getLocation();
        String state = UriComponentsBuilder.fromUri(location).build().getQueryParams().getFirst("state");
        assertThatThrownBy(() -> controller.callback("kakao", session, state, "abc", null)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> controller.callback("google", session, "wrong", "abc", null)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> controller.callback("google", session, state, null, "access_denied")).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> controller.callback("google", session, state, "abc", null)).isInstanceOf(BusinessException.class);
        server.verify();
    }
}
