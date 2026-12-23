package com.iyagi.iyagipharmacy_back.domain.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.iyagi.iyagipharmacy_back.domain.user.entity.User;
import com.iyagi.iyagipharmacy_back.domain.user.repository.UserRepository;
import com.iyagi.iyagipharmacy_back.domain.user.repository.SocialAccountRepository;
import jakarta.persistence.EntityManager;
import jakarta.servlet.http.Cookie;
import java.time.LocalDate;
import java.time.Period;
import java.time.ZoneId;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** 실제 보안 필터와 DB 세션을 통과하는 일반·자동 로그인 API를 검증한다. */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:login;MODE=MySQL",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "KAKAO_REST_API_KEY=test-client",
        "spring.ai.openai.api-key=login-test",
        "spring.ai.openai.base-url=http://127.0.0.1:1"
})
@AutoConfigureMockMvc
@Transactional
class LoginApiTests {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final String loginId = "login-test-" + UUID.randomUUID();

    @Autowired MockMvc mvc;
    @Autowired UserRepository users;
    @Autowired SocialAccountRepository socialAccounts;
    @Autowired PasswordEncoder passwords;
    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManager entityManager;

    /** 비밀번호가 해시로 저장된 소비자 계정을 각 테스트에 준비한다. */
    @BeforeEach
    void prepareUser() {
        users.save(new User(loginId, loginId + "@example.test", passwords.encode("Password!123"),
                "테스트사용자", loginId, LocalDate.of(1998, 6, 8), User.Gender.OTHER, "01012345678", "11560"));
    }

    /** 일반 세션의 쿠키와 현재 사용자 조회, 로그아웃 후 만료 처리를 확인한다. */
    @Test
    void logsInAndLogsOut() throws Exception {
        var login = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(Map.of("loginId", loginId, "password", "Password!123",
                                "autoLogin", false))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.role").value("CONSUMER"))
                .andExpect(jsonPath("$.data.fullName").value("테스트사용자"))
                .andExpect(jsonPath("$.data.email").value(loginId + "@example.test"))
                .andExpect(jsonPath("$.data.regionCode").value("11560"))
                .andReturn().getResponse();
        Cookie cookie = login.getCookie("IYAGI_SESSION");
        assertThat(cookie).isNotNull();
        assertThat(cookie.isHttpOnly()).isTrue();
        assertThat(cookie.getMaxAge()).isEqualTo(28800);
        // 실제 HTTP 요청처럼 앞선 로그인 요청의 영속성 컨텍스트를 재사용하지 않는다.
        entityManager.flush();
        entityManager.clear();
        mvc.perform(get("/api/auth/me").cookie(cookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.loginId").value(loginId))
                .andExpect(jsonPath("$.data.email").value(loginId + "@example.test"))
                .andExpect(jsonPath("$.data.profileImageUrl").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.data.regionCode").value("11560"))
                .andExpect(jsonPath("$.data.birthDate").value("1998-06-08"))
                .andExpect(jsonPath("$.data.age").value(Period.between(LocalDate.of(1998, 6, 8),
                        LocalDate.now(ZoneId.of("Asia/Seoul"))).getYears()));
        mvc.perform(get("/api/auth/me/profile-image").cookie(cookie))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PROFILE_IMAGE_NOT_FOUND"));
        mvc.perform(get("/api/staff/reservations").cookie(cookie))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        // CSRF 헤더 없이 쿠키만 전송한 상태 변경 요청은 거절한다.
        mvc.perform(post("/api/auth/logout").cookie(cookie))
                .andExpect(status().isForbidden());

        var csrf = mvc.perform(get("/api/auth/csrf")).andExpect(status().isOk()).andReturn().getResponse();
        String token = JSON.readTree(csrf.getContentAsString()).path("data").path("token").asText();
        mvc.perform(post("/api/auth/logout").cookie(cookie, csrf.getCookie("XSRF-TOKEN"))
                        .header("X-XSRF-TOKEN", token))
                .andExpect(status().isOk());
        mvc.perform(get("/api/auth/me").cookie(cookie))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_EXPIRED"));
        mvc.perform(post("/api/auth/logout").cookie(cookie, csrf.getCookie("XSRF-TOKEN"))
                        .header("X-XSRF-TOKEN", token))
                .andExpect(status().isOk());
    }

    private void createSocialTable() {
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS user_social_accounts (
                    id BIGINT AUTO_INCREMENT PRIMARY KEY, user_id BIGINT NOT NULL REFERENCES users(id),
                    provider VARCHAR(32) NOT NULL, provider_subject VARCHAR(255) NOT NULL,
                    UNIQUE (provider, provider_subject))
                """);
    }

    @Test
    void allowsAnonymousKakaoLoginAndChecksState() throws Exception {
        createSocialTable();
        mvc.perform(get("/api/v1/auth/oauth/kakao/start"))
                .andExpect(status().isFound());
        mvc.perform(get("/api/v1/auth/oauth/kakao/callback").param("state", "unknown").param("code", "code"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void blocksSocialStartUntilIdentityConstraintExists() throws Exception {
        // 이 테스트 컨텍스트는 전용 인메모리 H2를 사용한다.
        jdbc.execute("DROP TABLE IF EXISTS user_social_accounts");
        String start = "/api/v1/auth/oauth/kakao/start";
        mvc.perform(get(start)).andExpect(status().isServiceUnavailable());
        jdbc.execute("CREATE TABLE user_social_accounts (user_id BIGINT, provider VARCHAR, provider_subject VARCHAR)");
        try {
            mvc.perform(get(start)).andExpect(status().isServiceUnavailable());
            jdbc.execute("CREATE UNIQUE INDEX identity_pair ON user_social_accounts(provider, provider_subject)");
            mvc.perform(get(start)).andExpect(status().isFound());
        } finally {
            jdbc.execute("DROP TABLE user_social_accounts");
        }
    }

    @Test
    void findsMemberOnlyForMatchingSocialProviderAndSubject() {
        createSocialTable();
        long memberId = users.findByLoginId(loginId).orElseThrow().getId();
        jdbc.update("INSERT INTO user_social_accounts (user_id, provider, provider_subject) VALUES (?, ?, ?)",
                memberId, "google", "123");
        assertThat(socialAccounts.findUserId("kakao", "123")).isEmpty();
        jdbc.update("INSERT INTO user_social_accounts (user_id, provider, provider_subject) VALUES (?, ?, ?)",
                memberId, "kakao", "123");
        assertThat(socialAccounts.findUserId("kakao", "123")).contains(memberId);
        assertThat(socialAccounts.findUserId("kakao", "456")).isEmpty();
    }

    /** 자동 로그인은 14일 쿠키를 발급하며, 지난 세션은 현재 사용자 조회에서 거절한다. */
    @Test
    void expiresAutoLogin() throws Exception {
        var login = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(Map.of("loginId", loginId, "password", "Password!123",
                                "autoLogin", true))))
                .andExpect(status().isOk()).andReturn().getResponse();
        Cookie cookie = login.getCookie("IYAGI_SESSION");
        assertThat(cookie.getMaxAge()).isEqualTo(1209600);
        jdbc.update("UPDATE user_sessions SET expires_at = ?", Timestamp.from(Instant.EPOCH));
        // JDBC로 직접 변경한 만료 시각을 다음 조회가 다시 읽도록 영속성 컨텍스트를 비운다.
        entityManager.clear();
        mvc.perform(get("/api/auth/me").cookie(cookie))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_EXPIRED"));
    }

    /** 계정 부재와 비밀번호 오류가 동일하게 응답하고 쿠키 없는 조회는 구분한다. */
    @Test
    void hidesAccountExistence() throws Exception {
        for (String id : new String[] {loginId, "missing-user"}) {
            mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                            .content(JSON.writeValueAsString(Map.of("loginId", id, "password", "wrong",
                                    "autoLogin", false))))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
        }
        mvc.perform(get("/api/auth/me")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        mvc.perform(get("/api/staff/reservations")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }

    /** 약국 담당자는 자신과 연결된 약국 식별자를 로그인·상태 조회에서 받는다. */
    @Test
    void includesStaffPharmacyId() throws Exception {
        var user = users.findByLoginId(loginId).orElseThrow();
        jdbc.execute("CREATE TABLE IF NOT EXISTS pharmacies (id BIGINT PRIMARY KEY, staff_user_id BIGINT)");
        jdbc.update("UPDATE users SET role = 'PHARMACY_STAFF' WHERE id = ?", user.getId());
        jdbc.update("INSERT INTO pharmacies (id, staff_user_id) VALUES (?, ?)", 10L, user.getId());
        entityManager.clear();

        var login = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(Map.of("loginId", loginId, "password", "Password!123",
                                "autoLogin", false))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.role").value("PHARMACY_STAFF"))
                .andExpect(jsonPath("$.data.pharmacyId").value(10))
                .andReturn().getResponse();
        mvc.perform(get("/api/auth/me").cookie(login.getCookie("IYAGI_SESSION")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.pharmacyId").value(10));
    }
}
