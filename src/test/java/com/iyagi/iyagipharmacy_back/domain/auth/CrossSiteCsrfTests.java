package com.iyagi.iyagipharmacy_back.domain.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

/** 서로 다른 사이트에 배포한 프론트에서도 CSRF 쿠키를 보내 로그아웃할 수 있는지 검증한다. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:cross-site-csrf;MODE=MySQL",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.ai.openai.api-key=csrf-test",
        "spring.ai.openai.base-url=http://127.0.0.1:1",
        "app.auth.cookie-secure=true",
        "app.auth.same-site=None",
        "app.cors.allowed-origins=https://frontend.example"
})
@AutoConfigureMockMvc
class CrossSiteCsrfTests {
    @Autowired MockMvc mvc;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void oauthServletSessionCookieUsesCrossSitePolicy(@LocalServerPort int port) throws Exception {
        // 콜백은 state를 검증하기 위해 세션을 연다. 실제 컨테이너가 발급한 쿠키를 검사한다.
        var request = HttpRequest.newBuilder(URI.create(
                "http://localhost:" + port + "/api/v1/auth/oauth/kakao/callback")).GET().build();
        var response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.discarding());
        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.headers().allValues("Set-Cookie"))
                .anySatisfy(cookie -> assertThat(cookie).startsWith("JSESSIONID=")
                        .contains("SameSite=None", "Secure", "HttpOnly"));
    }

    /** CSRF 쿠키가 Secure·SameSite=None이고, 그 토큰으로 교차 사이트 로그아웃이 성공한다. */
    @Test
    void allowsCrossSiteLogoutWithCsrfToken() throws Exception {
        var csrf = mvc.perform(get("/api/auth/csrf").secure(true)
                        .header("Origin", "https://frontend.example"))
                .andExpect(status().isOk()).andReturn().getResponse();
        Cookie csrfCookie = csrf.getCookie("XSRF-TOKEN");
        // MockMvc의 Set-Cookie 문자열은 Servlet 쿠키의 SameSite 확장 속성을 생략하므로 쿠키 자체를 검사한다.
        assertThat(csrfCookie.getSecure()).isTrue();
        assertThat(csrfCookie.getAttribute("SameSite")).isEqualTo("None");
        assertThat(csrf.getHeader("Access-Control-Allow-Origin")).isEqualTo("https://frontend.example");
        String token = JSON.readTree(csrf.getContentAsString()).path("data").path("token").asText();

        mvc.perform(post("/api/auth/logout").secure(true)
                        .header("Origin", "https://frontend.example")
                        .header("X-XSRF-TOKEN", token)
                        .cookie(csrfCookie))
                .andExpect(status().isOk());
    }
}
