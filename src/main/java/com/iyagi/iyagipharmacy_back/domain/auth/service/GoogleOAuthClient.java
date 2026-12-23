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
public class GoogleOAuthClient {
    private final RestClient client;
    private final String clientId;
    private final String redirectUri;
    private final String secret;

    @org.springframework.beans.factory.annotation.Autowired
    public GoogleOAuthClient(@Value("${GOOGLE_CLIENT_ID:}") String clientId,
            @Value("${GOOGLE_REDIRECT_URI:http://localhost:5173/api/v1/auth/oauth/google/callback}") String redirectUri,
            @Value("${GOOGLE_CLIENT_SECRET:}") String secret) {
        this(clientId, redirectUri, secret, createClient());
    }

    GoogleOAuthClient(String clientId, String redirectUri, String secret, RestClient client) {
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
            throw new BusinessException(ErrorCode.GOOGLE_LOGIN_UNAVAILABLE);
        }
        return UriComponentsBuilder.fromUriString("https://accounts.google.com/o/oauth2/v2/auth")
                .queryParam("client_id", "{id}").queryParam("redirect_uri", "{redirect}")
                .queryParam("prompt", "select_account").queryParam("scope", "openid profile")
                .queryParam("response_type", "code").queryParam("state", "{state}")
                .encode().buildAndExpand(clientId, redirectUri, state).toUri();
    }

    /** 인가 코드를 토큰으로 교환한 뒤 UserInfo의 sub를 구글 계정 식별자로 사용한다. */
    public String fetchSubject(String code) {
        var form = new LinkedMultiValueMap<String, String>();
        form.add("grant_type", "authorization_code");
        form.add("client_id", clientId);
        form.add("redirect_uri", redirectUri);
        form.add("code", code);
        form.add("client_secret", secret);
        try {
            var token = client.post().uri("https://oauth2.googleapis.com/token")
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED).body(form)
                    .retrieve().body(Token.class);
            if (token == null || !StringUtils.hasText(token.accessToken())) {
                throw new BusinessException(ErrorCode.GOOGLE_LOGIN_UNAVAILABLE);
            }
            var user = client.get().uri("https://openidconnect.googleapis.com/v1/userinfo")
                    .headers(headers -> headers.setBearerAuth(token.accessToken()))
                    .retrieve().body(Profile.class);
            if (user == null || !StringUtils.hasText(user.sub())) {
                throw new BusinessException(ErrorCode.GOOGLE_LOGIN_UNAVAILABLE);
            }
            return user.sub();
        } catch (RestClientException ex) {
            throw new BusinessException(ErrorCode.GOOGLE_LOGIN_UNAVAILABLE);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Token(@JsonProperty("access_token") String accessToken) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Profile(String sub) {}
}
