package com.iyagi.iyagipharmacy_back.domain.auth;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

/** 수신 주소를 명시한 경우에만 실제 SMTP로 인증 메일 한 건을 보낸다. */
@EnabledIfEnvironmentVariable(named = "SIGNUP_SMTP_TEST_RECIPIENT", matches = ".+@.+")
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:signup-smtp",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.ai.openai.api-key=smtp-smoke",
        "spring.ai.openai.base-url=http://127.0.0.1:1"
})
@AutoConfigureMockMvc
class SignupSmtpSmokeTests {

    @Autowired
    private MockMvc mvc;

    /** 가짜 발송기 없이 가입 메일 API가 SMTP 서버에 메시지를 제출하는지 확인한다. */
    @Test
    void sendsSignupCodeUsingRealSmtp() throws Exception {
        String recipient = System.getenv("SIGNUP_SMTP_TEST_RECIPIENT");
        String body = JsonMapper.builder().build().writeValueAsString(Map.of("email", recipient));
        mvc.perform(post("/api/auth/email-verifications").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.success").value(true));
    }
}
