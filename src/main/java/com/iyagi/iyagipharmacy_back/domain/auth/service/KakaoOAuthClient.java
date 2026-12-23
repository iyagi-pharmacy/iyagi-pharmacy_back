package com.iyagi.iyagipharmacy_back.domain.auth.service;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import com.iyagi.iyagipharmacy_back.global.exception.ErrorCode;
import java.net.URI;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.UriComponentsBuilder;

@Component
public class KakaoOAuthClient {
    private final RestClient client;
    private final String clientId;
    private final String redirectUri;
    private final String secret;

    @org.springframework.beans.factory.annotation.Autowired
    public KakaoOAuthClient(@Value("${KAKAO_REST_API_KEY:}") String clientId,
            @Value("${KAKAO_REDIRECT_URI:http://localhost:5173/api/v1/auth/oauth/kakao/callback}") String redirectUri,
            @Value("${KAKAO_CLIENT_SECRET:}") String secret) {
        this(clientId, redirectUri, secret, createClient());
    }

    KakaoOAuthClient(String clientId, String redirectUri, String secret, RestClient client) {
        this.clientId = clientId;
        this.redirectUri = redirectUri;
        this.secret = secret;
        this.client = client;
    }

    private static RestClient createClient() {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(3000);
        factory.setReadTimeout(5000);
        return RestClient.builder().requestFactory(factory).build();
    }

    public URI authorizationUri(String state) {
        if (!StringUtils.hasText(clientId)) {
            throw new BusinessException(ErrorCode.KAKAO_LOGIN_UNAVAILABLE);
        }
        return UriComponentsBuilder.fromUriString("https://kauth.kakao.com/oauth/authorize")
                .queryParam("client_id", "{id}").queryParam("redirect_uri", "{redirect}")
                .queryParam("prompt", "login")
                .queryParam("response_type", "code").queryParam("state", "{state}")
                .encode().buildAndExpand(clientId, redirectUri, state).toUri();
    }

    /** 인가 코드를 토큰으로 교환한 뒤 사용자 정보 응답의 숫자 id를 카카오 계정 식별자로 사용한다. */
    public long fetchKakaoUserId(String code) {
        var form = new LinkedMultiValueMap<String, String>();
        form.add("grant_type", "authorization_code");
        form.add("client_id", clientId);
        form.add("redirect_uri", redirectUri);
        form.add("code", code);
        if (StringUtils.hasText(secret)) {
            form.add("client_secret", secret);
        }
        try {
            var token = client.post().uri("https://kauth.kakao.com/oauth/token")
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED).body(form)
                    .retrieve().body(Token.class);
            if (token == null || !StringUtils.hasText(token.accessToken())) {
                throw new BusinessException(ErrorCode.KAKAO_LOGIN_UNAVAILABLE);
            }
            var user = client.get().uri("https://kapi.kakao.com/v2/user/me")
                    .headers(headers -> headers.setBearerAuth(token.accessToken()))
                    .retrieve().body(KakaoUser.class);
            if (user == null || user.id() == null || user.id() <= 0) {
                throw new BusinessException(ErrorCode.KAKAO_LOGIN_UNAVAILABLE);
            }
            return user.id();
        } catch (RestClientException ex) {
            throw new BusinessException(ErrorCode.KAKAO_LOGIN_UNAVAILABLE);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Token(@JsonProperty("access_token") String accessToken) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record KakaoUser(Long id) {}
}
