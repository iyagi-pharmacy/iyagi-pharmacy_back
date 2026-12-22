package com.iyagi.iyagipharmacy_back.domain.consultation.controller;

import java.time.LocalDate;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import com.iyagi.iyagipharmacy_back.domain.auth.controller.LoginController;
import com.iyagi.iyagipharmacy_back.domain.auth.service.LoginSessionService;
import com.iyagi.iyagipharmacy_back.domain.user.entity.User;
import com.iyagi.iyagipharmacy_back.domain.user.repository.UserRepository;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;

import tools.jackson.databind.ObjectMapper;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:photo;MODE=MySQL",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.ai.openai.api-key=consultation-test",
        "spring.ai.openai.base-url=http://127.0.0.1:1"
})
@AutoConfigureMockMvc
class PhotoFileApiTests {

    // MockMvc로 실제 보안 필터를 거치는 HTTP 요청을 보낼 수 있다.
    @Autowired
    MockMvc mvc;

    @Autowired UserRepository users;
    @Autowired LoginSessionService sessions;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper objectMapper;

    // 테스트 사진은 실제 업로드 디렉터리와 분리된 임시 폴더에 저장한다.
    @TempDir static java.nio.file.Path folder;

    @DynamicPropertySource
    static void storage(DynamicPropertyRegistry registry) {
        registry.add("app.storage.root", folder::toString);
    }

    // 테스트마다 H2에 배포용 SQL을 적용해 파일 ID와 검증 상태를 초기화한다.
    @BeforeEach
    void prepare() throws Exception {
        jdbc.execute("DROP TABLE IF EXISTS consultation_photos");
        jdbc.execute(java.nio.file.Files.readString(java.nio.file.Path.of("docs/sql/045-photo.sql")));
    }

    private Cookie consumerSession(String loginId) {
        // 매번 독립적인 테스트 소비자를 만들어 실제 계정이나 비밀번호에 의존하지 않는다.
        User user = users.saveAndFlush(new User(
                loginId, loginId + "@example.test", null,
                "테스트회원", loginId, LocalDate.of(1998, 6, 8), User.Gender.OTHER,
                "01000000000", "11140"
        ));

        // 서버에 세션을 발급하고, 이후 요청에서 보안 필터가 읽을 쿠키로 전달한다.
        var session = sessions.loginLinkedMember(user.getId());
        return new Cookie(LoginController.COOKIE_NAME, session.token());
    }

    private static final String BASE = "/api/v1/files";
    private static final String REQUEST = BASE + "/upload-requests";

    private String body(String mime, int size) {
        return """
                {"purpose":"AI_CONSULTATION_PHOTO","mimeType":"%s","sizeBytes":%d}
                """.formatted(mime, size);
    }

    private String requestUrl(Cookie owner, String mime, int size) throws Exception {
        var response = mvc.perform(post(REQUEST).cookie(owner).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(body(mime, size)))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.expiresAt").exists())
                .andExpect(jsonPath("$.fileId").value(1)).andReturn().getResponse();
        return objectMapper.readTree(response.getContentAsByteArray()).get("uploadUrl").asText();
    }

    private byte[] image(String format) throws Exception {
        var out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB), format, out);
        return out.toByteArray();
    }

    @Test
    void verifiesOnlyOwnersUploadAndRejectsReplays() throws Exception {
        var owner = consumerSession("photo01");
        var other = consumerSession("photo02");
        var png = image("png");
        var url = requestUrl(owner, "image/png", png.length);
        // 업로드 전 완료 요청, 타인 접근, 서명 변조를 거절한 후 정상 요청이 가능한지 확인한다.
        var complete = BASE + "/1/complete";
        mvc.perform(post(complete).cookie(owner).with(csrf())).andExpect(status().isBadRequest());
        mvc.perform(put(url).cookie(other).with(csrf()).contentType("image/png").content(png))
                .andExpect(status().isForbidden());
        mvc.perform(put(url.replace("signature=", "signature=x")).cookie(owner).with(csrf())
                .contentType("image/png").content(png)).andExpect(status().isBadRequest());
        mvc.perform(put(url).cookie(owner).with(csrf()).contentType("image/png").content(png))
                .andExpect(status().isNoContent());
        mvc.perform(post(complete).cookie(other).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(post(complete).cookie(owner).with(csrf())).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("VERIFIED"))
                .andExpect(jsonPath("$.storageKey").doesNotExist());
        mvc.perform(put(url).cookie(owner).with(csrf()).contentType("image/png").content(png))
                .andExpect(status().isBadRequest());
        mvc.perform(get(BASE + "/1/content").cookie(owner)).andExpect(status().isMethodNotAllowed());
        // 검증을 마친 뒤 실제 파일이 사라지면 다시 완료 처리할 수 없어야 한다.
        var key = jdbc.queryForObject("SELECT storage_key FROM consultation_photos", String.class);
        java.nio.file.Files.delete(folder.resolve(key));
        mvc.perform(post(complete).cookie(owner).with(csrf())).andExpect(status().isBadRequest());
    }

    @Test
    void rejectsInvalidTickets() throws Exception {
        var owner = consumerSession("photo03");
        mvc.perform(post(REQUEST).with(csrf()).contentType("application/json").content(body("image/png", 12)))
                .andExpect(status().isUnauthorized());
        // 허용 범위를 벗어난 크기, 미지원 형식, 다른 용도의 요청은 발급 단계에서 거절한다.
        for (String input : java.util.List.of(body("image/png", 0), body("image/png", 10485761),
                body("image/gif", 100), body("image/png", 100).replace("AI_CONSULTATION_PHOTO", "PROFILE"))) {
            mvc.perform(post(REQUEST).cookie(owner).with(csrf()).contentType("application/json").content(input))
                    .andExpect(status().isBadRequest());
        }
        mvc.perform(post(BASE + "/999/complete").cookie(owner).with(csrf())).andExpect(status().isNotFound());
    }

    @Test
    void checksActualSizeFormatAndExpiry() throws Exception {
        var owner = consumerSession("photo04");
        var png = image("png");
        var url = requestUrl(owner, "image/jpeg", png.length);
        // JPEG로 신고한 뒤 PNG, 손상 데이터, 크기가 다른 본문을 보내 실제 파일 검사를 확인한다.
        for (byte[] data : java.util.List.of(png, new byte[png.length], new byte[png.length+1], new byte[1])) {
            mvc.perform(put(url).cookie(owner).with(csrf()).contentType("image/jpeg").content(data))
                    .andExpect(status().isBadRequest());
        }
        jdbc.update("UPDATE consultation_photos SET expires_at=0");
        mvc.perform(put(url).cookie(owner).with(csrf()).contentType("image/jpeg").content(png))
                .andExpect(status().isBadRequest());
    }

    @Test
    void verifiesWebpAfterRejectingMislabeledContent() throws Exception {
        var owner = consumerSession("photo06");
        // 16 × 16 WebP 이미지
        var webp = java.util.Base64.getDecoder().decode(
                "UklGRjoAAABXRUJQVlA4IC4AAACQAQCdASoQABAAAUAmJaACdLoAA5gA/vtV4/+lwf/S4P/pcH/pcH8bss4bpAAA");
        var url = requestUrl(owner, "image/webp", webp.length);
        mvc.perform(put(url).cookie(owner).with(csrf()).contentType("image/webp")
                .content(java.util.Arrays.copyOf(image("png"), webp.length))).andExpect(status().isBadRequest());
        mvc.perform(put(url).cookie(owner).with(csrf()).contentType("image/webp").content(webp))
                .andExpect(status().isNoContent());
        mvc.perform(post(BASE + "/1/complete").cookie(owner).with(csrf())).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("VERIFIED"));
    }

    @Test
    void verifiesJpeg() throws Exception {
        var owner = consumerSession("photo05");
        var jpg = image("jpeg");
        var url = requestUrl(owner, "image/jpeg", jpg.length);
        mvc.perform(put(url).cookie(owner).with(csrf()).contentType("image/jpeg").content(jpg))
                .andExpect(status().isNoContent());
        mvc.perform(post(BASE + "/1/complete").cookie(owner).with(csrf())).andExpect(status().isOk());
    }
}
