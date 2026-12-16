package com.iyagi.iyagipharmacy_back.domain.auth.service;

import static org.assertj.core.api.Assertions.*;

import com.iyagi.iyagipharmacy_back.domain.auth.controller.OAuthController;
import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.web.util.UriComponentsBuilder;

class KakaoOAuthTests {
    private final KakaoOAuthClient client = new KakaoOAuthClient("app", "https://app.test/callback");
    private final OAuthController controller = new OAuthController(client);
    private final MockHttpSession session = new MockHttpSession();

    @Test
    void acceptsCallbackOnceForStartingBrowser() {
        var uri = controller.start(session).getHeaders().getLocation();
        assertThat(uri.getHost()).isEqualTo("kauth.kakao.com");
        String state = UriComponentsBuilder.fromUri(uri).build().getQueryParams().getFirst("state");
        assertThatThrownBy(() -> controller.callback(new MockHttpSession(), state, "abc", null))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> controller.callback(session, "wrong", "abc", null))
                .isInstanceOf(BusinessException.class);

        assertThat(controller.callback(session, state, "abc", null).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThatThrownBy(() -> controller.callback(session, state, "abc", null)).isInstanceOf(BusinessException.class);
    }
}
