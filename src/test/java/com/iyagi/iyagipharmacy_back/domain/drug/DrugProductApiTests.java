package com.iyagi.iyagipharmacy_back.domain.drug;

import java.time.LocalDate;
import com.iyagi.iyagipharmacy_back.domain.auth.controller.LoginController;
import com.iyagi.iyagipharmacy_back.domain.auth.service.LoginSessionService;
import com.iyagi.iyagipharmacy_back.domain.user.entity.User;
import com.iyagi.iyagipharmacy_back.domain.user.repository.UserRepository;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:drug-api;MODE=MySQL", "spring.datasource.username=sa",
        "spring.datasource.password=", "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.ai.openai.api-key=test", "spring.ai.openai.base-url=http://127.0.0.1:1"
})
@AutoConfigureMockMvc
@Transactional
class DrugProductApiTests {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired UserRepository users;
    @Autowired LoginSessionService sessions;
    @Autowired ObjectMapper mapper;

    private Cookie login() {
        var member = users.saveAndFlush(new User("drugreader", "drug@example.test", null, "테스트회원",
                "품목조회", LocalDate.of(1998, 6, 8), User.Gender.OTHER, "01000000000", "11140"));
        return new Cookie(LoginController.COOKIE_NAME, sessions.loginLinkedMember(member.getId()).token());
    }

    @Test
    void opensSearchResultWithOfficialEvidenceAndMissingOptionalFields() throws Exception {
        Cookie cookie = login();
        String source = "https://nedrug.mfds.go.kr/pbp/CCBBB01/getItemDetail?itemSeq=202106092";
        jdbc.update("""
                insert into drug_products(item_code, name, category, indications, precautions, source_url)
                values (?, ?, ?, ?, ?, ?)
                """, "202106092", "검색테스트정", "일반의약품", "효능 원문", "주의 원문", source);
        var result = mvc.perform(get("/api/v1/drugs").param("query", " 테스트 ").cookie(cookie))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].name").value("검색테스트정"))
                .andReturn().getResponse();
        long id = mapper.readTree(result.getContentAsByteArray()).at("/data/items/0/productId").asLong();
        var detail = mvc.perform(get("/api/v1/drugs/{id}", id).cookie(cookie))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.productId").value(id))
                .andExpect(jsonPath("$.data.indications").value("효능 원문"))
                .andExpect(jsonPath("$.data.precautions").value("주의 원문"))
                .andExpect(jsonPath("$.data.sourceUrl").value(source)).andReturn().getResponse();
        assertThat(mapper.readTree(detail.getContentAsByteArray()).at("/data/adverseEffects").isNull()).isTrue();
    }

    @Test
    void distinguishesEmptySearchFromMissingProductAndInvalidInput() throws Exception {
        var cookie = login();
        mvc.perform(get("/api/v1/drugs").param("query", "없는품목").cookie(cookie))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items").isEmpty());
        mvc.perform(get("/api/v1/drugs/999999").cookie(cookie)).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("DRUG_PRODUCT_NOT_FOUND"));
        mvc.perform(get("/api/v1/drugs").param("query", " ").cookie(cookie)).andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/drugs").param("query", "정").param("page", "-1").cookie(cookie))
                .andExpect(status().isBadRequest());
    }

    @Test
    void pagesSameNameCandidatesAndTreatsWildcardsLiterally() throws Exception {
        var cookie = login();
        for (int i = 0; i < 21; i++) {
            jdbc.update("insert into drug_products(item_code, name) values (?, ?)", "code" + i, "같은이름");
        }
        mvc.perform(get("/api/v1/drugs").param("query", "이름").cookie(cookie))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items.length()").value(20))
                .andExpect(jsonPath("$.data.hasNext").value(true));
        mvc.perform(get("/api/v1/drugs").param("query", "이름").param("page", "1").cookie(cookie))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.hasNext").value(false));
        mvc.perform(get("/api/v1/drugs").param("query", "%").cookie(cookie))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items").isEmpty());
    }

    @Test
    void requiresLoginForBothRoutes() throws Exception {
        mvc.perform(get("/api/v1/drugs").param("query", "정")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/drugs/1")).andExpect(status().isUnauthorized());
    }
}
