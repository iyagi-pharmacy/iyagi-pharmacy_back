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
public class NaverOAuthClient {
    private final RestClient client;
    private final String clientId;
    private final String redirectUri;
    private final String secret;

    @org.springframework.beans.factory.annotation.Autowired
    public NaverOAuthClient(@Value("${NAVER_CLIENT_ID:}") String clientId,
            @Value("${NAVER_REDIRECT_URI:http://localhost:5173/api/v1/auth/oauth/naver/callback}") String redirectUri,
            @Value("${NAVER_CLIENT_SECRET:}") String secret) {
        this(clientId, redirectUri, secret, createClient());
    }

    NaverOAuthClient(String clientId, String redirectUri, String secret, RestClient client) {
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
        if (!StringUtils.hasText(clientId) || !StringUtils.hasText(secret)) {
            throw new BusinessException(ErrorCode.NAVER_LOGIN_UNAVAILABLE);
        }
        return UriComponentsBuilder.fromUriString("https://nid.naver.com/oauth2.0/authorize")
                .queryParam("client_id", "{id}").queryParam("redirect_uri", "{redirect}")
                .queryParam("auth_type", "reauthenticate")
                .queryParam("response_type", "code").queryParam("state", "{state}")
                .encode().buildAndExpand(clientId, redirectUri, state).toUri();
    }

    /** 토큰 교환에도 검증된 state를 보내고, 프로필 조회에 성공하면 response.id를 반환한다. */
    public String fetchSubject(String code, String state) {
        var form = new LinkedMultiValueMap<String, String>();
        form.add("grant_type", "authorization_code");
        form.add("client_id", clientId);
        form.add("state", state);
        form.add("code", code);
        form.add("client_secret", secret);
        try {
            var token = client.post().uri("https://nid.naver.com/oauth2.0/token")
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED).body(form)
                    .retrieve().body(Token.class);
            if (token == null || !StringUtils.hasText(token.accessToken())) {
                throw new BusinessException(ErrorCode.NAVER_LOGIN_UNAVAILABLE);
            }
            var user = client.get().uri("https://openapi.naver.com/v1/nid/me")
                    .headers(headers -> headers.setBearerAuth(token.accessToken()))
                    .retrieve().body(ProfileResult.class);
            if (user == null || !"00".equals(user.resultcode()) || user.response() == null
                    || !StringUtils.hasText(user.response().id())) {
                throw new BusinessException(ErrorCode.NAVER_LOGIN_UNAVAILABLE);
            }
            return user.response().id();
        } catch (RestClientException ex) {
            throw new BusinessException(ErrorCode.NAVER_LOGIN_UNAVAILABLE);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Token(@JsonProperty("access_token") String accessToken) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record ProfileResult(String resultcode, Profile response) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Profile(String id) {}
}
