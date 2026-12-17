package com.iyagi.iyagipharmacy_back.domain.auth.service;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

import com.iyagi.iyagipharmacy_back.domain.auth.controller.OAuthController;
import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import com.iyagi.iyagipharmacy_back.domain.user.repository.SocialAccountRepository;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.iyagi.iyagipharmacy_back.domain.auth.controller.SessionCookie;
import java.util.Optional;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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
    private final SocialAccountRepository accounts = mock(SocialAccountRepository.class);
    private final LoginSessionService sessions = mock(LoginSessionService.class);
    private final OAuthController controller = new OAuthController(client, mock(NaverOAuthClient.class), mock(), accounts, sessions, new SessionCookie(false, "Lax"));
    private final MockHttpSession session = new MockHttpSession();

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void exchangesCodeAndAcceptsCallbackOnceForStartingBrowser(boolean linked) {
        when(accounts.findUserId("kakao", "123")).thenReturn(linked ? Optional.of(42L) : Optional.empty());
        when(sessions.loginLinkedMember(42L)).thenReturn(new LoginSessionService.IssuedSession(null, "token", LoginSessionService.NORMAL_DURATION));
        session.setAttribute("signup.pending.kakaoUserId", 999L);
        var uri = controller.start("kakao", session, "/reservations?tab=active#latest").getHeaders().getLocation();
        assertThat(uri.getHost()).isEqualTo("kauth.kakao.com");
        var params = UriComponentsBuilder.fromUri(uri).build().getQueryParams();
        assertThat(params.getFirst("prompt")).isEqualTo("login");
        String state = params.getFirst("state");
        assertThatThrownBy(() -> controller.callback("kakao", new MockHttpSession(), state, "abc", null))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> controller.callback("kakao", session, "wrong", "abc", null))
                .isInstanceOf(BusinessException.class);

        server.expect(requestTo("https://kauth.kakao.com/oauth/token")).andExpect(method(HttpMethod.POST))
                .andExpect(content().string("grant_type=authorization_code&client_id=app&redirect_uri=https%3A%2F%2Fapp.test%2Fcallback&code=abc&client_secret=secret"))
                .andRespond(withSuccess("{\"access_token\":\"token\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://kapi.kakao.com/v2/user/me")).andExpect(header("Authorization", "Bearer token"))
                .andRespond(withSuccess("{\"id\":123}", MediaType.APPLICATION_JSON));
        var response = controller.callback("kakao", session, state, "abc", null);
        if (linked) {
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FOUND);
            assertThat(response.getHeaders().getLocation()).hasToString("/reservations?tab=active#latest");
            assertThat(response.getHeaders().getFirst("Set-Cookie")).contains("IYAGI_SESSION=token", "HttpOnly");
            assertThat(session.getAttribute("signup.pending.kakaoUserId")).isNull();
        } else {
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FOUND);
            assertThat(response.getHeaders().getLocation().getPath()).isEqualTo("/signup/social");
            assertThat(response.getHeaders().getLocation().getQuery()).isEqualTo("redirect=/reservations?tab=active#latest");
            assertThat(response.getHeaders().getLocation().getFragment()).isNotBlank();
        }
        assertThatThrownBy(() -> controller.callback("kakao", session, state, "abc", null)).isInstanceOf(BusinessException.class);
        verify(accounts).findUserId("kakao", "123");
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
