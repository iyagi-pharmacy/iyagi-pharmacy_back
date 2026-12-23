package com.iyagi.iyagipharmacy_back.domain.consultation.service;

import com.iyagi.iyagipharmacy_back.domain.auth.controller.LoginController;
import com.iyagi.iyagipharmacy_back.domain.auth.service.LoginSessionService;
import com.iyagi.iyagipharmacy_back.domain.user.entity.User;
import com.iyagi.iyagipharmacy_back.domain.user.repository.UserRepository;
import jakarta.servlet.http.Cookie;
import java.time.LocalDate;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

// ngram 전문 색인은 MySQL 전용이다. 지정한 로컬 포트에 매번 별도의 테스트 DB를 만든다.
@EnabledIfEnvironmentVariable(named = "RAG_TEST_MYSQL_PORT", matches = "[0-9]+")
@SpringBootTest(properties = {"spring.jpa.hibernate.ddl-auto=update", "spring.ai.openai.api-key=test",
        "spring.ai.openai.base-url=http://127.0.0.1:1", "spring.jpa.show-sql=false"})
@AutoConfigureMockMvc
class SymptomConsultationMysqlTests {
    private static final String DATABASE = "iyagi_rag_test_" + UUID.randomUUID().toString().replace("-", "");
    private static final String SOURCE = "https://nedrug.mfds.go.kr/pbp/CCBBB01/getItemDetail?itemSeq=";

    @DynamicPropertySource
    static void mysql(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:mysql://127.0.0.1:" + System.getenv("RAG_TEST_MYSQL_PORT")
                + "/" + DATABASE + "?createDatabaseIfNotExist=true&allowPublicKeyRetrieval=true&sslMode=DISABLED");
        registry.add("spring.datasource.username", () -> System.getenv("RAG_TEST_MYSQL_USER"));
        registry.add("spring.datasource.password", () -> System.getenv("RAG_TEST_MYSQL_PASSWORD"));
    }

    @AfterAll
    static void removeTestDatabase(@Autowired JdbcTemplate jdbc) {
        jdbc.execute("DROP DATABASE " + DATABASE);
    }

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired UserRepository users;
    @Autowired LoginSessionService sessions;
    @Autowired ObjectMapper mapper;
    @MockitoBean TitleModel titles;
    @MockitoBean SymptomModel model;

    @Test
    // Hibernate가 만든 빈 테스트 테이블을 #34 시점으로 맞추고 실제 #39 색인 SQL을 적용한다.
    @Sql(statements = {"ALTER TABLE drug_products DROP COLUMN interactions", """
            CREATE TABLE ai_conversations (id BIGINT AUTO_INCREMENT PRIMARY KEY, user_id BIGINT NOT NULL,
                title VARCHAR(50), title_source VARCHAR(12), mode VARCHAR(32) NOT NULL, messages JSON NOT NULL, created_at TIMESTAMP, updated_at TIMESTAMP);
            """})
    @Sql("file:docs/sql/039-drug-evidence-index.sql")
    void streamsAndRestoresCandidatesThenLooksUpTheSecondProductsCurrentLabel() throws Exception {
        insertProduct(31, "일반의약품", "기침 원문", SOURCE + "31");
        insertProduct(47, "일반의약품", "기침 원문", SOURCE + "47");
        insertProduct(51, "전문의약품", "기침 원문", SOURCE + "51");
        insertProduct(52, "일반의약품", "기침 원문", null);
        insertProduct(53, "일반의약품", "다른 효능", SOURCE + "53");

        jdbc.execute("""
                CREATE TABLE drug_product_ingredients(product_id BIGINT, ingredient_code VARCHAR(64),
                    amount DECIMAL(36,16), unit VARCHAR(120), basis TEXT)
                """);
        jdbc.update("UPDATE drug_products SET dosage_form='정제' WHERE id IN (31,47,53)");
        jdbc.update("""
                INSERT INTO drug_product_ingredients VALUES (31,'A',5,'mg','1정'),(47,'A',10,'mg','1정'),
                    (53,'A',5,'mg','1정'),(53,'B',NULL,NULL,NULL)
                """);
        var formulas = new SymptomEvidenceRepository(jdbc).formulas(List.of(31L, 47L, 53L));
        assertThat(formulas).containsOnlyKeys(31L, 47L);
        assertThat(formulas.get(31L)).isNotEqualTo(formulas.get(47L));

        var user = users.saveAndFlush(new User("ragtest", "rag@example.test", null, "검증회원", "검증계정",
                LocalDate.of(1998, 6, 8), User.Gender.OTHER, "01000000000", "11140"));
        Cookie cookie = new Cookie(LoginController.COOKIE_NAME, sessions.loginLinkedMember(user.getId()).token());
        String base = "/api/v1/ai/conversations";
        var room = mvc.perform(post(base).cookie(cookie).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"mode\":\"SYMPTOM\"}")).andExpect(status().isCreated()).andReturn();
        String url = base + "/" + body(room).required("conversationId").asLong();
        var stream = mvc.perform(get(url + "/events").cookie(cookie).accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(request().asyncStarted()).andReturn();

        String question = "기침이 나요.";
        when(model.plan(question, List.of())).thenReturn(new SymptomModel.Plan(SymptomModel.Route.SEARCH, List.of("기침"), null));
        // 검색 순위를 뒤집어야 두 번째 카드가 실제로 가리키는 PK는 31이 된다.
        var passages = List.of(new SymptomModel.Passage(1, "기침 원문", null, 1), new SymptomModel.Passage(2, "기침 원문", null, 1));
        when(model.select(question, passages, List.of(),
                new SymptomModel.Plan(SymptomModel.Route.SEARCH, List.of("기침"), null))).thenReturn(new SymptomModel.Selection(List.of(
                new SymptomModel.Match(2, "기침 원문"), new SymptomModel.Match(1, "기침 원문"))));
        long firstJob = send(url, cookie, question);
        JsonNode result = completedResult(stream, firstJob);
        var cards = result.required("cards");
        assertThat(cards.size()).isEqualTo(2);
        assertThat(cards.get(0).required("productId").asLong()).isEqualTo(47);
        var second = cards.get(1);
        assertThat(second.required("productId").asLong()).isEqualTo(31);
        long selectedId = second.required("productId").asLong();
        var detail = body(mvc.perform(get("/api/v1/drugs/{id}", selectedId).cookie(cookie))
                .andExpect(status().isOk()).andReturn()).required("data");
        assertThat(detail.required("productId").asLong()).isEqualTo(selectedId);
        assertThat(second.required("title")).isEqualTo(detail.required("name"));
        assertThat(second.required("description")).isEqualTo(detail.required("indications"));
        assertThat(second.required("sourceUrl")).isEqualTo(detail.required("sourceUrl"));

        var saved = history(url, cookie);
        long answerId = saved.at("/messages/1/messageId").asLong();
        assertThat(saved.at("/results/1/messageId").asLong()).isEqualTo(answerId);
        assertThat(saved.at("/results/1/productId")).isEqualTo(second.required("productId"));
        assertThat(saved.at("/messages/1/text").asString()).contains("기침 원문");

        jdbc.update("UPDATE drug_products SET precautions = ? WHERE id = ?", "갱신된 31번 주의사항", selectedId);
        String followUp = "두 번째 후보의 주의사항은?";
        when(model.plan(eq(followUp), argThat(turns -> turns.size() == 2
                && turns.getLast().candidates().get(1).productId() == 31L)))
                .thenReturn(new SymptomModel.Plan(SymptomModel.Route.FOLLOW_UP, List.of(),
                        new SymptomModel.Reference(answerId, 2, SymptomModel.Field.precautions)));
        long nextJob = send(url, cookie, followUp);
        assertThat(nextJob).isNotEqualTo(firstJob);
        completedResult(stream, nextJob);
        var reopened = history(url, cookie);
        assertThat(reopened.required("messages").size()).isEqualTo(4);
        assertThat(reopened.at("/messages/3/jobId").asLong()).isEqualTo(nextJob);
        assertThat(reopened.at("/messages/3/text").asString()).contains("갱신된 31번 주의사항", SOURCE + "31");
        assertThat(reopened.required("results")).isEqualTo(saved.required("results"));
        stream.getRequest().getAsyncContext().complete();
    }

    private void insertProduct(long id, String category, String effects, String source) {
        jdbc.update("""
                INSERT INTO drug_products(id, item_code, name, category, indications, precautions, source_url)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, id, Long.toString(id), "테스트품목" + id, category, effects, "이전 주의사항", source);
    }

    private long send(String url, Cookie cookie, String text) throws Exception {
        var payload = Map.of("mode", "SYMPTOM", "text", text, "clientMessageId", UUID.randomUUID().toString());
        return body(mvc.perform(post(url + "/messages").cookie(cookie).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsBytes(payload)))
                .andExpect(status().isAccepted()).andReturn()).required("jobId").asLong();
    }

    private JsonNode history(String url, Cookie cookie) throws Exception {
        return body(mvc.perform(get(url).cookie(cookie)).andExpect(status().isOk()).andReturn());
    }

    private JsonNode body(MvcResult result) {
        return mapper.readTree(result.getResponse().getContentAsByteArray());
    }

    private JsonNode completedResult(MvcResult stream, long jobId) {
        // 한 스트림에서 같은 jobId의 완성된 프레임만 읽고 delta → result → done을 검증한다.
        return await().atMost(Duration.ofSeconds(10)).until(() -> {
            var events = new java.util.ArrayList<String>();
            JsonNode result = null;
            String data = stream.getResponse().getContentAsString(StandardCharsets.UTF_8);
            int end = data.lastIndexOf("\n\n");
            if (end < 0) return null;
            for (String frame : data.substring(0, end).split("\n\n")) {
                String event = frame.lines().filter(line -> line.startsWith("event:")).findFirst().orElse("");
                String json = frame.lines().filter(line -> line.startsWith("data:")).findFirst().orElse("");
                if (json.isEmpty()) continue;
                JsonNode payload = mapper.readTree(json.substring(5));
                if (event.equals("event:title")) {
                    assertThat(payload.required("conversationId").asLong()).isPositive();
                    continue;
                }
                if (payload.required("jobId").asLong() != jobId) continue;
                events.add(event);
                if (event.equals("event:result")) result = payload;
            }
            if (!events.contains("event:done")) return null;
            assertThat(events).endsWith("event:result", "event:done");
            assertThat(events.subList(0, events.size() - 2)).isNotEmpty().containsOnly("event:delta");
            return result;
        }, java.util.Objects::nonNull);
    }
}
