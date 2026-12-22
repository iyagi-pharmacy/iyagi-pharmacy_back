package com.iyagi.iyagipharmacy_back.domain.auth;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import com.iyagi.iyagipharmacy_back.domain.auth.service.NaverOAuthClient;
import com.iyagi.iyagipharmacy_back.domain.auth.service.GoogleOAuthClient;
import java.time.LocalDate;
import java.time.ZoneId;
import java.net.URI;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.mock.web.MockHttpSession;
import com.iyagi.iyagipharmacy_back.domain.auth.service.KakaoOAuthClient;
import org.springframework.web.util.UriComponentsBuilder;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;

import com.iyagi.iyagipharmacy_back.domain.auth.service.SignupEmailVerificationService;
import com.iyagi.iyagipharmacy_back.domain.auth.service.SignupMailSender;
import com.iyagi.iyagipharmacy_back.domain.region.entity.Region;
import com.iyagi.iyagipharmacy_back.domain.region.repository.RegionRepository;
import jakarta.persistence.EntityManager;
import jakarta.servlet.http.Cookie;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.transaction.TestTransaction;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** 가입 요청부터 DB 저장과 파일 정리까지 검증하는 API 통합 테스트다. */
@SpringBootTest(properties = {
        "spring.datasource.url=${SIGNUP_TEST_DB_URL:jdbc:h2:mem:signup;MODE=MySQL}",
        "spring.datasource.username=${SIGNUP_TEST_DB_USERNAME:sa}",
        "spring.datasource.password=${SIGNUP_TEST_DB_PASSWORD:}",
        "spring.ai.openai.api-key=signup-test",
        "spring.ai.openai.base-url=http://127.0.0.1:1"
})
@AutoConfigureMockMvc
@Transactional // 각 테스트에서 추가한 회원과 약관 동의 행을 종료 시 롤백한다.
class SignupApiTests {

    private static final String SIGNUP_URL = "/api/auth/signup";
    private static final String NICKNAME_URL = "/api/auth/nickname-availability";
    private static final String EMAIL_URL = "/api/auth/email-verifications";
    private static final String TERMS_OF_SERVICE = "TERMS_OF_SERVICE";
    private static final String PRIVACY_COLLECTION_USE = "PRIVACY_COLLECTION_USE";
    private static final String PASSWORD = "Signup-Test-Password42!";
    private static final String PROFILE_URL = "/api/auth/me/profile";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    // 실제 업로드 경로 대신 테스트가 끝나면 정리되는 임시 디렉터리를 사용한다.
    @TempDir
    static Path storageRoot;

    // 반복 실행하거나 기존 MySQL에 연결해도 테스트 계정끼리 충돌하지 않도록 한다.
    private final String loginId = "signup-test-" + UUID.randomUUID();
    private String verifiedToken;

    /** H2에는 테스트 테이블을 생성하고, 실제 MySQL에서는 기존 스키마를 검증한다. */
    @DynamicPropertySource
    static void configureSchemaManagement(DynamicPropertyRegistry registry) {
        registry.add("app.storage.root", () -> storageRoot.toString());
        registry.add("spring.jpa.hibernate.ddl-auto", () -> {
            String testUrl = System.getenv("SIGNUP_TEST_DB_URL");
            if (testUrl == null || testUrl.isBlank()) {
                return "create-drop";
            }
            return "validate";
        });
    }

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private RegionRepository regions;

    /** 가입 테스트의 지역 코드를 실제 지역 목록에도 등록한다. */
    @BeforeEach
    void prepareRegion() {
        if (!regions.existsById("11560")) {
            regions.save(new Region("11560", "영등포구", "11", "서울특별시"));
        }
    }

    /** 비로그인 상태에서 지역 선택지를 조회하고 존재하지 않는 지역을 거부한다. */
    @Test
    void listsRegionsAndRejectsUnknownProvince() throws Exception {
        mvc.perform(get("/api/regions/provinces"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].code").value("11"));
        mvc.perform(get("/api/regions/districts").queryParam("provinceCode", "11"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].code").value("11560"));
        mvc.perform(get("/api/regions/districts").queryParam("provinceCode", "99"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("AUTH_011"));
    }

    /** Vite 개발 서버의 지역 조회 사전 요청에 허용 출처 헤더를 돌려준다. */
    @Test
    void allowsFrontendOriginForRegionRequests() throws Exception {
        mvc.perform(options("/api/regions/districts")
                        .header("Origin", "http://localhost:5173")
                        .header("Access-Control-Request-Method", "GET"))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .header().string("Access-Control-Allow-Origin", "http://localhost:5173"));
    }

    /** 화면 외부에서 임의 지역 코드를 보낸 가입 요청도 서버에서 거부한다. */
    @Test
    void rejectsUnknownRegionDuringSignup() throws Exception {
        Map<String, Object> request = validRequest();
        request.put("regionCode", "99999");
        signup(request).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("AUTH_011"));
    }

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private SignupEmailVerificationService emailVerification;

    // 테스트에서는 SMTP를 호출하지 않고 전달된 인증코드만 읽는다.
    @MockitoBean
    private SignupMailSender mailSender;

    /** 가입 전 공개 아이디 조회가 정규화와 중복 상태를 처리하는지 확인한다. */
    @Test
    void checksLoginIdBeforeAndAfterSignup() throws Exception {
        String url = "/api/auth/login-id-availability";
        mvc.perform(get(url).queryParam("loginId", loginId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.available").value(true));
        signup(validRequest()).andExpect(status().isCreated());
        mvc.perform(get(url).queryParam("loginId", "  " + loginId.toUpperCase(java.util.Locale.ROOT) + " "))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.available").value(false));
    }

    /** 메일 발송과 코드 확인을 로그인 없이 호출하고, 코드 재사용 시 거절되는지 확인한다. */
    @Test
    void issuesEmailProofThroughPublicEndpoints() throws Exception {
        String email = loginId + "@example.test";
        postJson(EMAIL_URL, Map.of("email", email))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.expiresInSeconds").value(600))
                .andExpect(jsonPath("$.data.resendAfterSeconds").value(60));
        String code = sentCode(email);
        Map<String, String> confirmation = Map.of("email", email, "code", code);
        postJson(EMAIL_URL + "/confirm", confirmation)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.emailVerificationToken").isString());
        postJson(EMAIL_URL + "/confirm", confirmation)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("AUTH_007"));
    }

    /** 재발송 대기 중 요청과, 다섯 번 실패한 뒤의 올바른 코드도 거절한다. */
    @Test
    void limitsResendsAndWrongCodeAttempts() throws Exception {
        String email = loginId + "@example.test";
        postJson(EMAIL_URL, Map.of("email", email)).andExpect(status().isAccepted());
        String code = sentCode(email);
        postJson(EMAIL_URL, Map.of("email", email))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("AUTH_008"));
        String wrong = code.equals("000000") ? "000001" : "000000";
        for (int attempt = 0; attempt < 5; attempt++) {
            postJson(EMAIL_URL + "/confirm", Map.of("email", email, "code", wrong))
                    .andExpect(status().isBadRequest());
        }
        postJson(EMAIL_URL + "/confirm", Map.of("email", email, "code", code))
                .andExpect(status().isBadRequest());
    }

    /** 만료된 인증코드의 사용을 거절한다. */
    @Test
    void rejectsExpiredEmailCode() throws Exception {
        String email = loginId + "@example.test";
        postJson(EMAIL_URL, Map.of("email", email)).andExpect(status().isAccepted());
        entityManager.flush();
        jdbc.update("update signup_email_verifications set code_expires_at = ? where email = ?",
                java.sql.Timestamp.valueOf("2000-01-01 00:00:00"), email);
        entityManager.clear();
        postJson(EMAIL_URL + "/confirm", Map.of("email", email, "code", sentCode(email)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("AUTH_007"));
    }

    /** 다른 이메일에 발급된 가입 증명으로는 계정을 만들 수 없다. */
    @Test
    void rejectsProofForAnEditedEmail() throws Exception {
        Map<String, Object> request = validRequest();
        request.put("email", "another-" + loginId + "@example.test");
        signup(request).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("AUTH_009"));
        assertAccountNotSaved();
    }

    /** 가입에 이미 사용한 증명으로 다른 아이디를 등록할 수 없다. */
    @Test
    void rejectsReusedEmailProof() throws Exception {
        var request = validRequest();
        signup(request).andExpect(status().isCreated());
        request.put("loginId", "other-" + loginId);
        request.put("nickname", "other-" + loginId.substring("signup-test-".length()));
        signup(request).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("AUTH_009"));
    }

    /** 등록된 이메일도 발송 응답은 동일하고, 올바른 코드로 확인한 뒤에만 가입 여부를 알려준다. */
    @Test
    void disclosesDuplicateEmailOnlyAfterCodeConfirmation() throws Exception {
        String email = loginId + "@example.test";
        insertExistingUser(email);
        postJson(EMAIL_URL, Map.of("email", email)).andExpect(status().isAccepted());
        postJson(EMAIL_URL + "/confirm", Map.of("email", email, "code", sentCode(email)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("AUTH_002"));
    }

    /** 일반 JSON 가입 후 소비자 역할, 비밀번호 해시, 약관 동의 두 건이 저장되는지 확인한다. */
    @Test
    void signsUpWithoutAProfileImage() throws Exception {
        signup(validRequest())
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.success").value(true));

        Map<String, Object> user = jdbc.queryForMap(
                "select id, role, password_hash, profile_image_storage_key from users where login_id = ?",
                loginId);
        assertThat(user.get("role")).isEqualTo("CONSUMER");
        assertThat(user.get("profile_image_storage_key")).isNull();
        String hash = (String) user.get("password_hash");
        assertThat(hash).isNotEqualTo(PASSWORD);
        assertThat(passwordEncoder.matches(PASSWORD, hash)).isTrue();

        // 가입한 사용자와 같은 약관 버전으로 동의 유형 두 건이 연결됐는지 직접 조회한다.
        assertThat(jdbc.queryForList("""
                select consent_type from user_consents
                where user_id = ? and document_version = ? and agreed_at is not null
                """, String.class, user.get("id"), "1.0"))
                .containsExactlyInAnyOrder(TERMS_OF_SERVICE, PRIVACY_COLLECTION_USE);
    }

    /** 가입을 공개해도 현재 사용자 조회 경로에는 인증이 필요한지 확인한다. */
    @Test
    void otherEndpointsStillRequireAuthentication() throws Exception {
        mvc.perform(get("/api/users/me"))
                .andExpect(status().isUnauthorized());
    }

    /** 비로그인 상태에서도 사용 가능 여부와 안내 메시지를 조회할 수 있다. */
    @Test
    void checksNicknameAvailabilityWithoutLogin() throws Exception {
        mvc.perform(get(NICKNAME_URL).queryParam("nickname", loginId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.available").value(true))
                .andExpect(jsonPath("$.message").value("사용 가능한 닉네임입니다."));
    }

    /** 가입 후에는 같은 닉네임을 조회하면 사용 불가로 응답한다. */
    @Test
    void reportsStoredNicknameAsUnavailable() throws Exception {
        Map<String, Object> request = validRequest();
        signup(request).andExpect(status().isCreated());

        mvc.perform(get(NICKNAME_URL).queryParam("nickname", loginId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.available").value(false))
                .andExpect(jsonPath("$.message").value("이미 사용 중인 닉네임입니다."));
        assertThat(jdbc.queryForObject("select nickname from users where login_id = ?", String.class, loginId))
                .isEqualTo(loginId);
    }

    /** 기존 닉네임을 다른 아이디와 이메일로 등록해도 중복으로 거절한다. */
    @Test
    void rejectsDuplicateNicknameDuringSignup() throws Exception {
        Map<String, Object> request = validRequest();
        String suffix = loginId.substring("signup-test-".length());
        request.put("nickname", "약이" + suffix);
        signup(request).andExpect(status().isCreated());

        request.put("loginId", "other-" + loginId);
        request.put("email", "other-" + loginId + "@example.test");
        request.put("nickname", "약이" + suffix);
        signup(request)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("AUTH_004"));
    }

    /** 빈 값, 앞뒤 또는 내부의 공백, 길이 제한 위반을 조회와 가입에서 동일하게 거절한다. */
    @ParameterizedTest
    @ValueSource(strings = {"", " 약이", "약이 ", "약 이", "약\t이", "약\u00a0이",
            "123456789012345678901234567890123456789012345678901"})
    void rejectsInvalidNicknameInBothEndpoints(String nickname) throws Exception {
        mvc.perform(get(NICKNAME_URL).queryParam("nickname", nickname))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("AUTH_005"));

        Map<String, Object> request = validRequest();
        request.put("nickname", nickname);
        signup(request)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("AUTH_005"));
    }

    /** 화면 검증을 건너뛴 요청이라도 잘못된 입력을 서버에서 거절한다. */
    @ParameterizedTest
    @MethodSource("invalidSignupInputs")
    void rejectsInvalidSignupInput(String field, Object value) throws Exception {
        Map<String, Object> request = validRequest();
        request.put(field, value);

        signup(request)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false));
        assertAccountNotSaved();
    }

    /** 나이의 양쪽 경곗값을 허용하고, 하이픈이 있는 전화번호는 숫자로 저장한다. */
    @ParameterizedTest
    @ValueSource(ints = {1, 120})
    void acceptsAgeBoundsAndNormalizesPhone(int age) throws Exception {
        Map<String, Object> request = validRequest();
        LocalDate birthDate = LocalDate.now(ZoneId.of("Asia/Seoul")).minusYears(age);
        request.put("birthDate", birthDate.toString());
        signup(request).andExpect(status().isCreated());
        assertThat(jdbc.queryForObject("select birth_date from users where login_id = ?", LocalDate.class, loginId))
                .isEqualTo(birthDate);
        assertThat(jdbc.queryForObject("select phone_number from users where login_id = ?", String.class, loginId))
                .isEqualTo("01012345678");
    }

    /** 기존 이동전화 식별번호도 길이에 맞으면 허용하고 하이픈 없이 저장한다. */
    @ParameterizedTest
    @ValueSource(strings = {"0111234567", "011-123-4567", "01612345678", "017-1234-5678",
            "0181234567", "019-1234-5678"})
    void acceptsLegacyMobileNumbers(String phoneNumber) throws Exception {
        Map<String, Object> request = validRequest();
        request.put("phoneNumber", phoneNumber);
        signup(request).andExpect(status().isCreated());
        assertThat(jdbc.queryForObject("select phone_number from users where login_id = ?", String.class, loginId))
                .isEqualTo(phoneNumber.replace("-", ""));
    }

    /** 멀티파트에서 선택 사진을 생략하면 가입에 성공하고 사진 키는 NULL인지 확인한다. */
    @Test
    void acceptsMultipartSignupWithNoProfileImagePart() throws Exception {
        signupMultipart()
                .andExpect(status().isCreated());

        assertThat(imageKey()).isNull();
    }

    /** 각 이미지 형식에서 파일과 DB 키가 생성되고, 트랜잭션 롤백 후 함께 정리되는지 확인한다. */
    @ParameterizedTest
    @ValueSource(strings = {"jpeg", "png"})
    void storesTheSelectedPhotoAndRemovesItIfTheTransactionRollsBack(String format) throws Exception {
        MockMultipartFile photo = photo(format);
        signupMultipart(photo)
                .andExpect(status().isCreated());

        // 테스트 트랜잭션 안에서 JDBC로 사진 키를 조회하기 전에 JPA 변경을 반영한다.
        entityManager.flush();
        String key = imageKey();
        assertThat(key).startsWith("profile-images/").endsWith(format.equals("jpeg") ? ".jpg" : ".png");
        Path stored = storageRoot.resolve(key);
        assertThat(Files.readAllBytes(stored)).isEqualTo(photo.getBytes());

        // 가입 때 저장한 사진은 로그인한 본인만 조회할 수 있다.
        String imageUrl = "/api/auth/me/profile-image";
        mvc.perform(get(imageUrl)).andExpect(status().isUnauthorized());
        var login = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsBytes(Map.of(
                                "loginId", loginId, "password", PASSWORD, "autoLogin", false))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.profileImageUrl").value(imageUrl))
                .andReturn().getResponse();
        var cookie = login.getCookie("IYAGI_SESSION");
        mvc.perform(get("/api/auth/me").cookie(cookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.profileImageUrl").value(imageUrl));
        mvc.perform(get(imageUrl).cookie(cookie))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().contentType("image/" + format))
                .andExpect(content().bytes(photo.getBytes()));

        // 테스트 중간에 트랜잭션을 끝내 완료 콜백이 실행된 바로 다음 상태를 확인한다.
        TestTransaction.flagForRollback();
        TestTransaction.end();

        assertThat(stored).doesNotExist();
        assertAccountNotSaved();
    }

    /** 프로필 수정 후 현재 사용자 조회와 사진 응답에 새 값이 반영되는지 확인한다. */
    @Test
    void updatesProfileAndReplacesPhoto() throws Exception {
        regions.save(new Region("11680", "강남구", "11", "서울특별시"));
        signupMultipart(photo("jpeg")).andExpect(status().isCreated());
        Cookie cookie = loginForProfile();
        entityManager.flush();
        String originalKey = imageKey();

        // 본인의 닉네임을 그대로 보내고 사진을 생략해도 다른 항목은 수정할 수 있다.
        mvc.perform(multipart(HttpMethod.PUT, PROFILE_URL).file(profile(loginId, "11680"))
                        .cookie(cookie).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.phoneNumber").value("01098765432"))
                .andExpect(jsonPath("$.data.regionCode").value("11680"));
        assertThat(imageKey()).isEqualTo(originalKey);

        MockMultipartFile replacement = photo("png");
        mvc.perform(multipart(HttpMethod.PUT, PROFILE_URL).file(profile("수정닉네임", "11680"))
                        .file(replacement).cookie(cookie).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.nickname").value("수정닉네임"));
        String replacementKey = imageKey();
        assertThat(replacementKey).isNotEqualTo(originalKey);
        assertThat(storageRoot.resolve(originalKey)).exists();
        entityManager.clear();
        mvc.perform(get("/api/auth/me").cookie(cookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.nickname").value("수정닉네임"))
                .andExpect(jsonPath("$.data.phoneNumber").value("01098765432"))
                .andExpect(jsonPath("$.data.regionCode").value("11680"));
        mvc.perform(get("/api/auth/me/profile-image").cookie(cookie))
                .andExpect(status().isOk())
                .andExpect(content().bytes(replacement.getBytes()));

        TestTransaction.flagForRollback();
        TestTransaction.end();
        assertThat(storageRoot.resolve(replacementKey)).doesNotExist();
    }

    /** 인증·CSRF·입력 검증 실패 시 기존 프로필을 보존한다. */
    @Test
    void rejectsInvalidProfileUpdates() throws Exception {
        signupMultipart().andExpect(status().isCreated());
        Cookie cookie = loginForProfile();
        entityManager.flush();
        String takenNickname = "taken-" + loginId.substring("signup-test-".length());
        jdbc.update("""
                insert into users (login_id, email, full_name, nickname, phone_number, role)
                values (?, ?, '테스트', ?, '01012345678', 'CONSUMER')
                """, takenNickname, takenNickname + "@example.test", takenNickname);

        mvc.perform(multipart(HttpMethod.PUT, PROFILE_URL).file(profile("새닉네임", "11560")).with(csrf()))
                .andExpect(status().isUnauthorized());
        mvc.perform(multipart(HttpMethod.PUT, PROFILE_URL).file(profile("새닉네임", "11560")).cookie(cookie))
                .andExpect(status().isForbidden());
        mvc.perform(multipart(HttpMethod.PUT, PROFILE_URL).file(profile("새닉네임", "99999"))
                        .cookie(cookie).with(csrf()))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("AUTH_011"));
        mvc.perform(multipart(HttpMethod.PUT, PROFILE_URL).file(profile(takenNickname, "11560"))
                        .cookie(cookie).with(csrf()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("AUTH_004"));
        var fake = new MockMultipartFile("profileImage", "fake.png", "image/png", new byte[]{1, 2, 3});
        mvc.perform(multipart(HttpMethod.PUT, PROFILE_URL).file(profile("새닉네임", "11560")).file(fake)
                        .cookie(cookie).with(csrf()))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("AUTH_003"));
        mvc.perform(get("/api/auth/me").cookie(cookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.nickname").value(loginId))
                .andExpect(jsonPath("$.data.phoneNumber").value("01012345678"))
                .andExpect(jsonPath("$.data.regionCode").value("11560"));
    }

    private Cookie loginForProfile() throws Exception {
        return mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsBytes(Map.of(
                                "loginId", loginId, "password", PASSWORD, "autoLogin", false))))
                .andExpect(status().isOk()).andReturn().getResponse().getCookie("IYAGI_SESSION");
    }

    private MockMultipartFile profile(String nickname, String regionCode) {
        return new MockMultipartFile("profile", "", MediaType.APPLICATION_JSON_VALUE,
                JSON.writeValueAsBytes(Map.of("nickname", nickname, "phoneNumber", "010-9876-5432",
                        "regionCode", regionCode)));
    }

    /** 파일명과 MIME 유형이 PNG여도 실제 사진이 아니면 회원 저장 없이 거절되는지 확인한다. */
    @Test
    void rejectsFilesThatPretendToBeImages() throws Exception {
        var fake = new MockMultipartFile("profileImage", "profile.png", "image/png", new byte[]{1, 2, 3});
        signupMultipart(fake)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("AUTH_003"));
        assertAccountNotSaved();
    }

    /** 같은 요청에 사진을 두 장 넣으면 가입이 거절되는지 확인한다. */
    @Test
    void rejectsMoreThanOneProfileImage() throws Exception {
        signupMultipart(photo("png"), photo("jpeg"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("AUTH_003"));
        assertAccountNotSaved();
    }

    /** 사진이 5MB를 초과하면 API가 413으로 응답하는지 확인한다. */
    @Test
    void rejectsProfileImagesOverFiveMegabytes() throws Exception {
        var oversized = new MockMultipartFile(
                "profileImage", "large.png", "image/png", new byte[5 * 1024 * 1024 + 1]);
        signupMultipart(oversized)
                .andExpect(status().isContentTooLarge())
                .andExpect(jsonPath("$.code").value("COMMON_004"));
        assertAccountNotSaved();
    }

    /** 각각의 필수 필드를 하나씩 생략해 서버가 400으로 응답하는지 확인한다. */
    @ParameterizedTest
    @MethodSource("requiredFields")
    void rejectsMissingRequiredInput(String field) throws Exception {
        Map<String, Object> request = validRequest();
        request.remove(field);

        signup(request)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false));
    }

    /** 두 필수 약관 중 어느 한 종류만 동의해도 가입할 수 없는지 확인한다. */
    @ParameterizedTest
    @MethodSource("requiredConsentTypes")
    void rejectsSignupWhenOnlyOneRequiredConsentIsProvided(String providedConsent) throws Exception {
        Map<String, Object> request = validRequest();
        request.put("consents", List.of(consent(providedConsent)));

        signup(request)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false));
    }

    /** 동의 건수가 맞아도 같은 종류가 반복되면 사용자가 저장되지 않는지 확인한다. */
    @Test
    void rejectsDuplicateConsentTypesWithoutSavingAUser() throws Exception {
        Map<String, Object> request = validRequest();
        request.put("consents", List.of(consent(TERMS_OF_SERVICE), consent(TERMS_OF_SERVICE)));

        signup(request)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false));
        assertThat(jdbc.queryForObject(
                "select count(*) from users where login_id = ?", Integer.class, loginId)).isZero();
    }

    /** 이메일이 달라도 이미 등록된 아이디에는 아이디 중복 코드를 반환하는지 확인한다. */
    @Test
    void rejectsDuplicateLoginIdEvenWhenTheEmailIsDifferent() throws Exception {
        signup(validRequest())
                .andExpect(status().is2xxSuccessful())
                .andExpect(jsonPath("$.success").value(true));

        Map<String, Object> duplicate = validRequest();
        duplicate.put("email", "another-" + loginId + "@example.test");

        signup(duplicate)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value("AUTH_001"));
    }

    /** 아이디가 달라도 이미 등록된 이메일에는 이메일 중복 코드를 반환하는지 확인한다. */
    @Test
    void rejectsDuplicateEmailEvenWhenTheLoginIdIsDifferent() throws Exception {
        Map<String, Object> duplicate = validRequest();
        // 코드 확인 직후 다른 경로에서 이메일이 선점된 경우를 재현한다.
        insertExistingUser((String) duplicate.get("email"));

        signup(duplicate)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("AUTH_002"));
    }

    @MockitoBean
    private KakaoOAuthClient kakao;

    @MockitoBean
    private GoogleOAuthClient google;

    @MockitoBean
    private NaverOAuthClient naver;

    @ParameterizedTest
    @ValueSource(strings = {"kakao", "naver", "google"})
    void newSocialMemberSignsUpThenLogsInWithSameAccount(String provider) throws Exception {
        if (System.getenv("SIGNUP_TEST_DB_URL") == null) {
            jdbc.execute("""
                    CREATE TABLE IF NOT EXISTS user_social_accounts (
                        id BIGINT AUTO_INCREMENT PRIMARY KEY, user_id BIGINT NOT NULL REFERENCES users(id),
                        provider VARCHAR(32) NOT NULL, provider_subject VARCHAR(255) NOT NULL,
                        UNIQUE(provider, provider_subject))
                    """);
        }
        long subject = ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);
        when(kakao.fetchKakaoUserId("test-code")).thenReturn(subject);
        when(naver.fetchSubject(eq("test-code"), anyString())).thenReturn("naver-" + subject);
        when(google.fetchSubject("test-code")).thenReturn("google-" + subject);
        when(google.authorizationUri(anyString()))
                .thenAnswer(call -> URI.create("https://example.test/authorize?state=" + call.getArgument(0)));
        when(naver.authorizationUri(anyString()))
                .thenAnswer(call -> URI.create("https://example.test/authorize?state=" + call.getArgument(0)));
        when(kakao.authorizationUri(anyString()))
                .thenAnswer(call -> URI.create("https://example.test/authorize?state=" + call.getArgument(0)));
        var browser = new MockHttpSession();
        String first = signupAttempt(browser, provider);
        // 첫 폼이 열린 뒤 같은 브라우저에서 다른 계정으로 인증한다.
        when(kakao.fetchKakaoUserId("test-code")).thenReturn(subject + 1);
        when(naver.fetchSubject(eq("test-code"), anyString())).thenReturn("second-" + subject);
        when(google.fetchSubject("test-code")).thenReturn("second-" + subject);
        String second = signupAttempt(browser, provider);
        byte[] body = JSON.writeValueAsBytes(validRequest());
        String url = "/api/auth/social-signup";
        mvc.perform(post(url).session(browser).header("X-Signup-Attempt", first)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SOCIAL_SIGNUP_EXPIRED"));
        mvc.perform(post(url).header("X-Signup-Attempt", second)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SOCIAL_SIGNUP_EXPIRED"));
        assertAccountNotSaved();
        // 같은 이메일 인증 토큰으로 현재 폼을 제출할 수 있어야 한다.
        mvc.perform(multipart(url).file(new MockMultipartFile("signup", "", MediaType.APPLICATION_JSON_VALUE, body))
                        .session(browser).header("X-Signup-Attempt", second))
                .andExpect(status().isCreated());
        mvc.perform(post(url).session(browser).header("X-Signup-Attempt", second)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SOCIAL_SIGNUP_EXPIRED"));

        var login = socialCallback(browser, provider).andExpect(status().isFound())
                .andExpect(redirectedUrl("/"))
                .andReturn().getResponse();
        var cookie = login.getCookie("IYAGI_SESSION");
        assertThat(cookie).isNotNull();
        mvc.perform(get("/api/auth/me").cookie(cookie)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.loginId").value(loginId))
                .andExpect(jsonPath("$.data.birthDate").value("1998-06-08"));
    }

    private String signupAttempt(MockHttpSession browser, String provider) throws Exception {
        String location = socialCallback(browser, provider).andExpect(status().isFound())
                .andReturn().getResponse().getRedirectedUrl();
        URI uri = URI.create(location);
        assertThat(uri.getPath()).isEqualTo("/signup/social");
        return UUID.fromString(uri.getFragment()).toString();
    }

    private ResultActions socialCallback(MockHttpSession browser, String provider) throws Exception {
        String location = mvc.perform(get("/api/v1/auth/oauth/" + provider + "/start").session(browser))
                .andExpect(status().isFound()).andReturn().getResponse().getRedirectedUrl();
        String state = UriComponentsBuilder.fromUriString(location)
                .build().getQueryParams().getFirst("state");
        return mvc.perform(get("/api/v1/auth/oauth/" + provider + "/callback").session(browser)
                .param("state", state).param("code", "test-code"));
    }

    /** 파일 없는 가입을 JSON 요청으로 전송한다. */
    private ResultActions signup(Map<String, Object> request) throws Exception {
        return postJson(SIGNUP_URL, request);
    }

    /** 각 인증 요청을 JSON으로 전송한다. */
    private ResultActions postJson(String url, Map<String, ?> request) throws Exception {
        return mvc.perform(post(url)
                .contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(request)));
    }

    /** 가짜 발송기로 전달된 이메일 인증코드를 얻는다. */
    private String sentCode(String email) {
        var code = ArgumentCaptor.forClass(String.class);
        verify(mailSender).sendCode(eq(email), code.capture());
        return code.getValue();
    }

    /** 이미 사용 중인 이메일을 로컬 테스트 트랜잭션 안에서 준비한다. */
    private void insertExistingUser(String email) {
        String existing = "existing-" + loginId.substring("signup-test-".length());
        jdbc.update("""
                insert into users (login_id, email, nickname, role, full_name, phone_number)
                values (?, ?, ?, 'CONSUMER', '기존 회원', '01012345678')
                """, existing, email, existing);
    }

    /** JSON 가입 파트와 지정한 개수의 사진 파트로 멀티파트 요청을 구성한다. */
    private ResultActions signupMultipart(MockMultipartFile... photos) throws Exception {
        var request = multipart(SIGNUP_URL).file(new MockMultipartFile(
                "signup", "signup.json", MediaType.APPLICATION_JSON_VALUE, JSON.writeValueAsBytes(validRequest())));
        for (MockMultipartFile photo : photos) {
            request.file(photo);
        }
        return mvc.perform(request);
    }

    /** 외부 파일 의존성 없이 디코딩이 가능한 작은 JPG 또는 PNG를 생성한다. */
    private static MockMultipartFile photo(String format) throws Exception {
        var pixels = new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB);
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(pixels, format, bytes);
        return new MockMultipartFile("profileImage", "photo." + format, "image/" + format, bytes.toByteArray());
    }

    /** 현재 테스트 계정의 사진 저장 키를 DB에서 직접 읽는다. */
    private String imageKey() {
        return jdbc.queryForObject("select profile_image_storage_key from users where login_id = ?",
                String.class, loginId);
    }

    /** 요청이 거절되거나 트랜잭션이 롤백된 뒤 사용자 행이 없는지 확인한다. */
    private void assertAccountNotSaved() {
        assertThat(jdbc.queryForObject("select count(*) from users where login_id = ?", Integer.class, loginId))
                .isZero();
    }

    /** 누락 시 가입을 거절해야 하는 JSON 필드 목록이다. */
    private static Stream<String> requiredFields() {
        return Stream.of("loginId", "password", "email", "fullName", "nickname",
                "birthDate", "gender", "phoneNumber", "regionCode", "emailVerificationToken", "consents");
    }

    /** 필수 약관을 한 종류씩 보내는 테스트에 사용하는 입력 목록이다. */
    private static Stream<String> requiredConsentTypes() {
        return Stream.of(TERMS_OF_SERVICE, PRIVACY_COLLECTION_USE);
    }

    /** 비밀번호 구성, 이름, 나이, 국내 휴대전화의 잘못된 입력 예시다. */
    private static Stream<Arguments> invalidSignupInputs() {
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Seoul"));
        return Stream.of(
                Arguments.of("password", "lowercase!123"),
                Arguments.of("password", "UPPERCASE!123"),
                Arguments.of("password", "NoSpecial123"),
                Arguments.of("password", "Abcdef한글"),
                Arguments.of("password", "Short!"),
                Arguments.of("fullName", " 김 "),
                Arguments.of("fullName", "김１"),
                Arguments.of("birthDate", today.plusDays(1).toString()),
                Arguments.of("birthDate", today.minusYears(1).plusDays(1).toString()),
                Arguments.of("birthDate", today.minusYears(121).toString()),
                Arguments.of("birthDate", "19980228"),
                Arguments.of("birthDate", 19980228),
                Arguments.of("birthDate", "1998-02-30"),
                Arguments.of("phoneNumber", "01212345678"),
                Arguments.of("phoneNumber", "01512345678"),
                Arguments.of("phoneNumber", "011123456"),
                Arguments.of("phoneNumber", "011123456789"),
                Arguments.of("phoneNumber", "010-123-4567"),
                Arguments.of("phoneNumber", "01012A45678"),
                Arguments.of("phoneNumber", "0101234567"));
    }

    /** 각 테스트가 필요한 필드만 바꿀 수 있도록 정상 가입 데이터를 새로 만든다. */
    private Map<String, Object> validRequest() {
        String email = loginId + "@example.test";
        if (verifiedToken == null) {
            emailVerification.sendCode(email, loginId);
            verifiedToken = emailVerification.confirmCode(email, sentCode(email));
        }
        var request = new HashMap<String, Object>(Map.of(
                "loginId", loginId,
                "password", PASSWORD,
                "email", email,
                "fullName", "가입테스트",
                "nickname", loginId,
                "birthDate", "1998-06-08",
                "gender", "OTHER",
                "phoneNumber", "010-1234-5678",
                "regionCode", "11560",
                "consents", List.of(consent(TERMS_OF_SERVICE), consent(PRIVACY_COLLECTION_USE))
        ));
        request.put("emailVerificationToken", verifiedToken);
        return request;
    }

    /** 테스트에서 사용할 특정 약관 버전의 동의 데이터를 만든다. */
    private static Map<String, String> consent(String type) {
        return Map.of("type", type, "documentVersion", "1.0");
    }
}
