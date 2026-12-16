package com.iyagi.iyagipharmacy_back.domain.auth.service;

import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import com.iyagi.iyagipharmacy_back.global.exception.ErrorCode;
import java.net.URI;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.util.UriComponentsBuilder;

@Component
public class KakaoOAuthClient {
    private final String clientId;
    private final String redirectUri;
    public KakaoOAuthClient(@Value("${KAKAO_REST_API_KEY:}") String clientId,
            @Value("${KAKAO_REDIRECT_URI:http://localhost:5173/api/v1/auth/oauth/kakao/callback}") String redirectUri) {
        this.clientId = clientId;
        this.redirectUri = redirectUri;
    }

    public URI authorizationUri(String state) {
        if (!StringUtils.hasText(clientId)) {
            throw new BusinessException(ErrorCode.KAKAO_LOGIN_UNAVAILABLE);
        }
        return UriComponentsBuilder.fromUriString("https://kauth.kakao.com/oauth/authorize")
                .queryParam("client_id", "{id}").queryParam("redirect_uri", "{redirect}")
                .queryParam("response_type", "code").queryParam("state", "{state}")
                .encode().buildAndExpand(clientId, redirectUri, state).toUri();
    }
}
