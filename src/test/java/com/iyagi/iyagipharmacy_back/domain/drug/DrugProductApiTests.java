package com.iyagi.iyagipharmacy_back.domain.drug;

import com.iyagi.iyagipharmacy_back.domain.auth.controller.LoginController;
import com.iyagi.iyagipharmacy_back.domain.auth.service.LoginSessionService;
import com.iyagi.iyagipharmacy_back.domain.drug.service.InteractionService;
import com.iyagi.iyagipharmacy_back.domain.user.entity.User;
import com.iyagi.iyagipharmacy_back.domain.user.repository.UserRepository;
import jakarta.servlet.http.Cookie;
import java.time.LocalDate;
import java.util.List;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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
    @BeforeAll
    static void durTables(@Autowired JdbcTemplate jdbc) {
        jdbc.execute("CREATE TABLE dur_sync(id INT PRIMARY KEY, status VARCHAR, source_name VARCHAR, source_url VARCHAR, data_as_of DATE)");
        jdbc.execute("CREATE TABLE dur_products(product_id BIGINT PRIMARY KEY, sync_id INT)");
        jdbc.execute("""
                CREATE TABLE dur_interactions(first_drug_id BIGINT, second_drug_id BIGINT,
                rule_code VARCHAR, dur_seq_low VARCHAR, dur_seq_high VARCHAR, reason VARCHAR)
                """);
    }

    private MockHttpServletRequestBuilder check(String ids) {
        return post("/api/v1/drugs/interaction-checks").with(csrf()).contentType("application/json")
                .content("{\"productIds\":" + ids + "}");
    }

    private void seedDur() {
        jdbc.update("INSERT INTO drug_products(id,item_code,name) VALUES (101,'001','약'),(102,'002','약'),(103,'003','약')");
        jdbc.update("INSERT INTO dur_sync VALUES (1,'READY','식약처 DUR 품목정보','https://www.data.go.kr/data/15059486/openapi.do','2026-12-22')");
        jdbc.update("INSERT INTO dur_products VALUES (101,1),(102,1)");
    }

    @Test
    void matchesOfficialRulesInEitherOrder() throws Exception {
        var cookie = login();
        seedDur();
        jdbc.update("""
                INSERT INTO dur_interactions VALUES (101,102,'A','2','2','근거2'),
                    (101,102,'A','1','1','근거1'),(101,102,'A','3','3','근거2')
                """);
        for (String ids : new String[]{"[101,102]", "[102,101]"}) {
            mvc.perform(check(ids).cookie(cookie)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.result").value("RULE_MATCHED"))
                    .andExpect(jsonPath("$.data.reason").value("근거1\n근거2"))
                    .andExpect(jsonPath("$.data.sources[0].name").value("식약처 DUR 품목정보"))
                    .andExpect(jsonPath("$.data.sources[0].url").value("https://www.data.go.kr/data/15059486/openapi.do"))
                    .andExpect(jsonPath("$.data.dataAsOf").value("2026-12-22"));
        }
        jdbc.update("UPDATE dur_interactions SET reason=NULL WHERE dur_seq_low='2'");
        mvc.perform(check("[101,102]").cookie(cookie)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.result").value("UNDETERMINED"));
    }

    @Test
    void distinguishesNoRuleFromIncompleteCoverageAndSyncFailure() throws Exception {
        var cookie = login();
        seedDur();
        mvc.perform(check("[101,102]").cookie(cookie)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.result").value("NO_RULE_FOUND"))
                .andExpect(jsonPath("$.data.reason").value(Matchers.containsString("안전하다는 뜻은 아닙니다")))
                .andExpect(jsonPath("$.data.dataAsOf").value("2026-12-22"));
        mvc.perform(check("[101,103]").cookie(cookie)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.result").value("UNDETERMINED"));
        jdbc.update("UPDATE dur_sync SET status='FAILED'");
        mvc.perform(check("[101,102]").cookie(cookie)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.result").value("UNDETERMINED"))
                .andExpect(jsonPath("$.data.sources").isEmpty())
                .andExpect(jsonPath("$.data.dataAsOf").value(Matchers.nullValue()));
    }

    @Test
    void rejectsInvalidIdsAndNonConsumers() throws Exception {
        mvc.perform(check("[101,102]")).andExpect(status().isUnauthorized());
        mvc.perform(check("[101,102]").with(user("staff").roles("PHARMACY_STAFF")))
                .andExpect(status().isForbidden());
        var cookie = login();
        seedDur();
        for (String ids : new String[]{"null","[]","[101]","[101,102,103]","[101,101]","[101,999]",
                "[101,null]","[101,0]","[101,-1]","[101,102.5]","[101,\"약\"]"}) {
            mvc.perform(check(ids).cookie(cookie)).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("COMMON_001"))
                    .andExpect(jsonPath("$.fieldErrors").isMap()).andExpect(jsonPath("$.requestId").isNotEmpty());
        }
    }

    @Test
    void returnsUndeterminedWhenDurTablesCannotBeRead() {
        var isolated = new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:h2:mem:dur-missing;DB_CLOSE_DELAY=-1", "sa", ""));
        isolated.execute("CREATE TABLE drug_products(id BIGINT PRIMARY KEY)");
        isolated.update("INSERT INTO drug_products VALUES (101),(102)");
        var service = new InteractionService(isolated);
        assertThat(service.check(List.of(101L, 102L)).result().name()).isEqualTo("UNDETERMINED");
    }
}
