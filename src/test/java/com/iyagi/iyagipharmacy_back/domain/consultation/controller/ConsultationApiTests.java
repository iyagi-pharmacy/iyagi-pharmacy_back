package com.iyagi.iyagipharmacy_back.domain.consultation.controller;

import com.iyagi.iyagipharmacy_back.domain.consultation.service.ConsultationService;
import com.iyagi.iyagipharmacy_back.domain.consultation.service.TitleModel;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;

import com.iyagi.iyagipharmacy_back.domain.consultation.service.SymptomConsultation;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import static org.mockito.Mockito.when;
import com.iyagi.iyagipharmacy_back.domain.consultation.dto.ConsultationCard;
import java.time.LocalDate;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import org.springframework.security.test.context.support.WithMockUser;
import static org.assertj.core.api.Assertions.assertThat;

import com.iyagi.iyagipharmacy_back.domain.auth.controller.LoginController;
import com.iyagi.iyagipharmacy_back.domain.auth.service.LoginSessionService;
import com.iyagi.iyagipharmacy_back.domain.user.entity.User;
import com.iyagi.iyagipharmacy_back.domain.user.repository.UserRepository;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

// 테스트 전용 H2 DB로 애플리케이션을 시작한다.
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:consultation;MODE=MySQL",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.ai.openai.api-key=consultation-test",
        "spring.ai.openai.base-url=http://127.0.0.1:1"
})
@AutoConfigureMockMvc
class ConsultationApiTests {

    // MockMvc로 실제 보안 필터를 거치는 HTTP 요청을 보낼 수 있다.
    @Autowired
    MockMvc mvc;

    @Autowired UserRepository users;
    @Autowired LoginSessionService sessions;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper objectMapper;
    @Autowired ConsultationService consultationService;
    @MockitoBean TitleModel titles;
    @MockitoBean SymptomConsultation symptoms;

    @BeforeEach
    void prepareConversationTable() {
        // 테스트용 H2에 상담 테이블을 준비한다. 로컬 MySQL에는 영향을 주지 않는다.
        jdbc.execute("""
            CREATE TABLE IF NOT EXISTS ai_conversations (
                id BIGINT AUTO_INCREMENT PRIMARY KEY,
                user_id BIGINT NOT NULL REFERENCES users(id),
                title VARCHAR(50), title_source VARCHAR(12), mode VARCHAR(32) NOT NULL,
                messages JSON NOT NULL,
                created_at TIMESTAMP NOT NULL,
                updated_at TIMESTAMP NOT NULL
            )
            """);
    }

    private void seedHistory(long conversationId, String history) {
        // H2는 UTF-8 바이트로 전달한 값을 JSON 배열로 읽고, 문자열로 전달한 값은 다시 인코딩한다.
        jdbc.update("UPDATE ai_conversations SET messages = ? WHERE id = ?",
                history.getBytes(java.nio.charset.StandardCharsets.UTF_8), conversationId);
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

    // 상담방을 생성하고 ID를 반환하는 메서드
    private long createConversation(Cookie cookie) throws Exception {
        // 전달받은 소비자의 세션으로 상담방을 만들고, 서버가 발급한 ID를 반환한다.
        var response = mvc.perform(post("/api/v1/ai/conversations")
                        .cookie(cookie)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"mode":"SYMPTOM"}
                            """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.conversationId").isNumber())
                .andReturn().getResponse();

        return objectMapper.readTree(response.getContentAsByteArray())
                .required("conversationId")
                .asLong();
    }

    // ----------------------- 테스트 함수 -----------------------

    @Test
    void onlyOwnerCanRenameAndBothViewsShowTheNewTitle() throws Exception {
        Cookie owner = consumerSession("title-owner");
        Cookie other = consumerSession("title-other");
        String base = "/api/v1/ai/conversations";
        String room = base + "/" + createConversation(owner);
        String body = "{\"title\":\"  내 상담 기록  \"}";
        mvc.perform(patch(room + "/title").cookie(other).with(csrf()).contentType("application/json").content(body))
                .andExpect(status().isForbidden());
        for (String invalid : List.of("   ", "가".repeat(51))) {
            mvc.perform(patch(room + "/title").cookie(owner).with(csrf()).contentType("application/json")
                    .content("{\"title\":\"" + invalid + "\"}")).andExpect(status().isBadRequest());
        }
        mvc.perform(patch(room + "/title").cookie(owner).with(csrf()).contentType("application/json").content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.title").value("내 상담 기록"));
        mvc.perform(get(room).cookie(owner)).andExpect(jsonPath("$.title").value("내 상담 기록"));
        mvc.perform(get(base).cookie(owner)).andExpect(jsonPath("$.items[0].title").value("내 상담 기록"));
    }

    // 테스트 1: 비로그인 사용자가 상담 목록 조회 테스트
    @Test
    void rejectsAnonymousConversationListRequest() throws Exception {
        // 로그인 쿠키 없이 상담 목록을 요청한다.
        mvc.perform(get("/api/v1/ai/conversations"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }

    // 테스트 2: 소비자가 상담방을 만든 뒤, 서버가 돌려준 ID로 그 방을 다시 열 수 있는지 검증
    @Test
    @Transactional
    void consumerCreatesAndReadsEmptyConversation() throws Exception {
        Cookie cookie = consumerSession("consumer-one");
        String url = "/api/v1/ai/conversations";

        // ① 로그인한 소비자가 CSRF 토큰과 함께 상담방 생성을 요청한다.
        var response = mvc.perform(post(url)
                        .cookie(cookie)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"mode":"SYMPTOM"}
                            """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.conversationId").isNumber())
                .andReturn().getResponse();

        // ② 생성 응답에서 실제 ID를 꺼낸다. 테스트 DB가 부여할 번호를 미리 가정하지 않는다.
        long conversationId = objectMapper.readTree(response.getContentAsByteArray())
                .required("conversationId")
                .asLong();

        // ③ 같은 소비자가 그 ID로 상세를 열면, 방금 만든 모드와 빈 대화 이력이 보여야 한다.
        mvc.perform(get(url + "/" + conversationId).cookie(cookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.conversationId").value(conversationId))
                .andExpect(jsonPath("$.mode").value("SYMPTOM"))
                .andExpect(jsonPath("$.messages").isArray())
                .andExpect(jsonPath("$.messages").isEmpty())
                .andExpect(jsonPath("$.results").isArray())
                .andExpect(jsonPath("$.results").isEmpty());
    }

    // 테스트 3: 잘못된 입력에 400 Bad Request가 반환되는지 검증
    @Test
    @Transactional
    void rejectsInvalidConversationInputs() throws Exception {
        Cookie cookie = consumerSession("invalid-input-user");
        String url = "/api/v1/ai/conversations";

        // 생성 요청: mode가 빠졌거나 지원하지 않는 값이면 400을 반환한다.
        // 유효한 세션과 CSRF 토큰을 함께 보내 입력 검증까지 도달하게 한다.
        for (String body : new String[]{"{}", "{\"mode\":\"UNKNOWN\"}"}) {
            mvc.perform(post(url)
                            .cookie(cookie)
                            .with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("COMMON_001"));
        }

        // 목록 요청: 해석할 수 없는 커서를 보내면 입력 오류로 처리한다.
        mvc.perform(get(url).cookie(cookie).param("cursor", "abc"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("COMMON_001"));

        // 상세 요청: 상담방 ID는 양수여야 하므로 0을 보내면 400을 반환한다.
        // '/0' 사용 이유: 잘못된 ID와 존재하지 않는 ID를 구분하기 위함
        mvc.perform(get(url + "/0").cookie(cookie))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("COMMON_001"));
    }

    // 테스트 4: 두 소비자가 각각 상담방을 만들었을 때, 목록에 본인 상담만 조회되는지 검증
    @Test
    @Transactional
    void listsOnlyConversationsOwnedByCurrentConsumer() throws Exception {
        String url = "/api/v1/ai/conversations";

        // 서로 다른 소비자 두 명이 같은 조건으로 상담방을 하나씩 만든다.
        Cookie consumerA = consumerSession("list-user-a");
        Cookie consumerB = consumerSession("list-user-b");
        long conversationA = createConversation(consumerA);
        long conversationB = createConversation(consumerB);

        // A의 목록은 정확히 한 건이고, 그 ID는 A가 생성한 상담방이어야 한다.
        mvc.perform(get(url).cookie(consumerA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].conversationId").value(conversationA));

        // 같은 URL에 B의 쿠키를 보내면 B의 상담방 한 건만 반환돼야 한다.
        mvc.perform(get(url).cookie(consumerB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].conversationId").value(conversationB));
    }

    // 테스트 5: 상담 상세 조회에서 403과 404를 구분하는 테스트
    @Test
    @Transactional
    void returnsNotFoundForOtherUsersConversationAndMissingConversation() throws Exception {
        String url = "/api/v1/ai/conversations";

        Cookie owner = consumerSession("detail-owner");
        Cookie other = consumerSession("detail-other");
        long conversationId = createConversation(owner);

        // 다른 소비자의 상담 ID로 요청해도 상담방의 존재 여부를 알 수 없어야 한다.
        mvc.perform(get(url + "/" + conversationId).cookie(other))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("CONVERSATION_NOT_FOUND"))
                .andExpect(jsonPath("$.messages").doesNotExist())
                .andExpect(jsonPath("$.results").doesNotExist());

        // 같은 소비자가 테스트 DB에 없는 양수 ID를 조회하면 404를 반환한다.
        mvc.perform(get(url + "/" + Long.MAX_VALUE).cookie(other))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("CONVERSATION_NOT_FOUND"));
    }

    // 테스트 6: 약국 담당자가 소비자 전용 상담 API에 접근하면 403 Forbidden이 반환되는지 검증
    @Test
    @WithMockUser(roles = "PHARMACY_STAFF")
    void rejectsPharmacyStaffFromConsumerConversationApis() throws Exception {
        String url = "/api/v1/ai/conversations";

        // 생성: 올바른 본문과 CSRF 토큰을 보내 역할 제한 때문에 거절되는지 확인한다.
        mvc.perform(post(url)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"mode":"SYMPTOM"}
                            """))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        // 목록: 약국 담당자는 소비자 상담 목록을 조회할 수 없다.
        mvc.perform(get(url))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        // 상세: 상담방의 존재 여부를 조회하기 전에 역할 검사에서 거절돼야 한다.
        mvc.perform(get(url + "/1"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        // 유효한 CSRF 토큰을 보내야 403의 원인이 소비자 역할 검사인지 확인할 수 있다.
        mvc.perform(post(url + "/1/messages")
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {
                            "mode": "SYMPTOM",
                            "text": "약 정보가 궁금해요.",
                            "clientMessageId": "ai-msg-demo-01"
                        }
                        """))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        // 약국 담당자의 요청은 SSE 연결을 열거나 상담방을 조회하기 전에 거절되어야 한다.
        mvc.perform(get(url + "/1/events")
                    .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    @Test
    @Transactional
    void rejectsMessageFromAnotherConsumerWithoutSavingIt() throws Exception {
        // A와 B 모두 소비자로 로그인하고, 상담방은 A의 세션으로 만든다.
        Cookie owner = consumerSession("msg-owner");
        Cookie other = consumerSession("msg-other");
        long conversationId = createConversation(owner);
        String roomUrl = "/api/v1/ai/conversations/" + conversationId;

        // 유효한 본문과 CSRF 토큰을 보내고, 요청자만 B로 바꾼다.
        mvc.perform(post(roomUrl + "/messages")
                .cookie(other)
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {
                            "mode": "SYMPTOM",
                            "text": "약 정보가 궁금해요.",
                            "clientMessageId": "other-user-msg-01"
                        }
                        """))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        // 소유자 A가 다시 열었을 때, 거절된 B의 메시지가 이력에 없어야 한다.
        mvc.perform(get(roomUrl).cookie(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages").isArray())
                .andExpect(jsonPath("$.messages").isEmpty());
    }

    // 테스트 7: 갱신 시각이 같은 상담 21개가 두 페이지에 중복 및 누락 없이 나오는지 검증
    @Test
    @Transactional
    void listsConversationsAcrossPagesWhenUpdatedTimesAreEqual() throws Exception {
        String url = "/api/v1/ai/conversations";
        Cookie consumer = consumerSession("paging-user");
        var createdIds = new ArrayList<Long>();

        // 같은 소비자의 상담 21개를 만들고 갱신 시각을 고정해 ID 정렬 조건을 검증한다.
        for (int i = 0; i < 21; i++) {
            long id = createConversation(consumer);
            createdIds.add(id);
            jdbc.update("""
                UPDATE ai_conversations
                SET updated_at = '2026-12-10 09:00:00'
                WHERE id = ?
                """, id);
        }

        // 첫 페이지에는 ID가 큰 상담부터 20개가 나오고, 다음 페이지 커서가 있어야 한다.
        var firstResponse = mvc.perform(get(url).cookie(consumer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(20))
                .andReturn().getResponse();

        var firstPage = objectMapper.readTree(firstResponse.getContentAsByteArray());
        var firstItems = firstPage.required("items");
        for (int i = 0; i < 20; i++) {
            long actualId = firstItems.get(i).required("conversationId").asLong();
            assertThat(actualId).isEqualTo(createdIds.get(20 - i));
        }

        // 클라이언트처럼 서버가 반환한 커서를 그대로 두 번째 요청에 사용한다.
        String cursor = firstPage.required("nextCursor").asString();
        assertThat(cursor).isNotBlank();

        var secondResponse = mvc.perform(get(url).cookie(consumer).param("cursor", cursor))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].conversationId").value(createdIds.getFirst()))
                .andReturn().getResponse();

        // 마지막 페이지는 nextCursor 필드를 포함하고, 그 값은 명시적으로 null이어야 한다.
        var secondPage = objectMapper.readTree(secondResponse.getContentAsByteArray());
        assertThat(secondPage.required("nextCursor").isNull()).isTrue();
    }

    // 테스트 8: 상담방을 다시 열었을 때 질문・답변 순서, 첨부 파일명, 결과 카드와 출처가 복원되는지 검증
    @Test
    @Transactional
    void restoresMessagesAttachmentsAndResultCards() throws Exception {
        Cookie owner = consumerSession("history-owner");
        long conversationId = createConversation(owner);

        // 테스트용 상담 이력: 첫 메시지는 사진을 첨부한 질문, 두 번째는 결과 카드가 있는 답변이다.
        String history = """
            [
              {
                "messageId": 301,
                "role": "USER",
                "text": "사진을 확인해 주세요.",
                "createdAt": "2026-12-10T09:00:00+09:00",
                "attachments": [{
                  "fileName": "sample.png",
                  "url": "https://private.example.test/original.png",
                  "storageKey": "private/consultations/sample.png"
                }]
              },
              {
                "messageId": 302,
                "role": "ASSISTANT",
                "text": "조회 결과입니다.",
                "createdAt": "2026-12-10T09:01:00+09:00",
                "results": [{
                  "title": "품목 정보",
                  "description": "테스트용 품목 설명",
                  "sourceName": "테스트 출처",
                  "sourceUrl": "https://example.test/products/1"
                }]
              }
            ]
            """;

        seedHistory(conversationId, history);

        var response = mvc.perform(get("/api/v1/ai/conversations/" + conversationId).cookie(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.conversationId").value(conversationId))

                // 질문과 답변이 저장된 순서대로 복원되고, 첨부 파일명이 표시돼야 한다.
                .andExpect(jsonPath("$.messages.length()").value(2))
                .andExpect(jsonPath("$.messages[0].messageId").value(301))
                .andExpect(jsonPath("$.messages[0].role").value("USER"))
                .andExpect(jsonPath("$.messages[0].text").value("사진을 확인해 주세요."))
                .andExpect(jsonPath("$.messages[0].attachments[0].fileName").value("sample.png"))
                .andExpect(jsonPath("$.messages[1].messageId").value(302))
                .andExpect(jsonPath("$.messages[1].role").value("ASSISTANT"))
                .andExpect(jsonPath("$.messages[1].text").value("조회 결과입니다."))

                // 결과 카드는 답변 메시지 302와 연결되고, 저장된 설명과 출처를 포함해야 한다.
                .andExpect(jsonPath("$.results.length()").value(1))
                .andExpect(jsonPath("$.results[0].messageId").value(302))
                .andExpect(jsonPath("$.results[0].title").value("품목 정보"))
                .andExpect(jsonPath("$.results[0].description").value("테스트용 품목 설명"))
                .andExpect(jsonPath("$.results[0].sourceName").value("테스트 출처"))
                .andExpect(jsonPath("$.results[0].sourceUrl").value("https://example.test/products/1"))
                .andReturn().getResponse();

        // 원본 사진 URL과 내부 저장소 키가 응답 어디에도 노출되지 않는지 확인한다.
        assertThat(response.getContentAsString()).doesNotContain(
                "https://private.example.test/original.png",
                "private/consultations/sample.png"
        );
    }

    // 접수 응답에 담긴 messageId와 상세 조회에서 읽은 messageId가 같은지 검사
    @Test
    @Transactional
    void ownerSendsMessageAndReadsItFromHistory() throws Exception {
        Cookie owner = consumerSession("msg-success");
        long conversationId = createConversation(owner);
        String roomUrl = "/api/v1/ai/conversations/" + conversationId;

        // 상담방을 만든 소비자의 세션으로 첫 질문을 보낸다.
        var response = mvc.perform(post(roomUrl + "/messages")
                    .cookie(owner)
                    .with(csrf())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                        {
                            "mode": "SYMPTOM",
                            "text": "약 정보가 궁금해요.",
                            "clientMessageId": "owner-msg-01"
                        }
                        """))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.jobId").isNumber())
                .andExpect(jsonPath("$.message.messageId").isNumber())
                .andExpect(jsonPath("$.message.role").value("USER"))
                .andExpect(jsonPath("$.message.text").value("약 정보가 궁금해요."))
                .andExpect(jsonPath("$.message.createdAt").isString())
                .andReturn().getResponse();

        // 서버가 발급한 ID를 사용해야 테스트 DB의 번호에 의존하지 않는다.
        long messageId = objectMapper.readTree(response.getContentAsByteArray())
                .required("message")
                .required("messageId")
                .asLong();

        // 별도의 상세 조회 요청으로 방금 접수한 질문이 이력에 들어갔는지 확인한다.
        mvc.perform(get(roomUrl).cookie(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages[0].messageId").value(messageId))
                .andExpect(jsonPath("$.messages[0].role").value("USER"))
                .andExpect(jsonPath("$.messages[0].text").value("약 정보가 궁금해요."));
    }

    // 상담방 소유자가 SSE 구독을 요청하면 200 응답과 함께 비동기 스트림이 열리는지 확인
    @Test
    @Transactional
    void ownerCanSubscribeToConversationEvents() throws Exception {
        Cookie owner = consumerSession("sse-owner");
        long conversationId = createConversation(owner);

        mvc.perform(get("/api/v1/ai/conversations/" + conversationId + "/events")
                    .cookie(owner)
                    .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM))
                // SSE는 연결을 열어 둔 채 이후 이벤트를 보내므로 비동기 처리가 시작돼야 한다.
                .andExpect(request().asyncStarted());
    }

    // 다른 소비자가 같은 상담방의 SSE 구독을 요청하면 스트림을 열기 전에 403으로 거부하는지 확인
    @Test
    @Transactional
    void otherConsumerCannotSubscribeToConversationEvents() throws Exception {
        Cookie owner = consumerSession("sse-room-owner");
        Cookie other = consumerSession("sse-room-other");
        long conversationId = createConversation(owner);

        // A가 만든 방의 URL로 요청하되 로그인 쿠키는 B의 것을 사용한다.
        // A가 만든 방의 URL로 요청하되 로그인 쿠키는 B의 것을 사용한다.
        mvc.perform(get("/api/v1/ai/conversations/" + conversationId + "/events")
                        .cookie(other)
                        .accept(MediaType.TEXT_EVENT_STREAM, MediaType.APPLICATION_JSON))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"))
                // 권한 검사는 스트림을 열기 전에 끝나야 한다.
                .andExpect(request().asyncNotStarted());

    }

    // 같은 상담방의 여러 연결을 모두 보관하고, 방별로 해당 방의 연결만 조회하는지 확인
    @Test
    void keepsSubscribersSeparateByConversation() throws Exception {
        var streams = new ConsultationEventsStreams();

        // 한 사용자가 7번 상담방을 두개의 탭에서 열고, 8번 상담방도 별도로 연 상황을 만든다.
        var firstTab = streams.open(7L);
        var secondTab = streams.open(7L);
        var otherRoom = streams.open(8L);

        assertThat(streams.subscribers(7L))
                .containsExactlyInAnyOrder(firstTab, secondTab); // 7번 상담방에는 두 개의 탭에 연결만 있어야 한다.
        assertThat(streams.subscribers(8L)).containsExactly(otherRoom); // 8번 방을 조회했을 떄 7번 방의 연결이 섞이지 않아야 한다.
        assertThat(streams.subscribers(9L)).isEmpty(); // 아무도 구독하지 않은 9번 방은 빈 목록을 반환해야 한다.
    }

    // 질문을 접수한 뒤 상담 상세를 다시 조회하면, 전송한 두 조각이 하나의 최종 답변으로 복원되는지 확인한다.
    @Test
    void restoresFinalAssistantReplyFromConversationDetail() throws Exception {
        Cookie owner = consumerSession("reply-history");
        long conversationId = createConversation(owner);
        String roomUrl = "/api/v1/ai/conversations/" + conversationId;

        String expectedReply = "증상이 언제 시작됐나요?";
        when(symptoms.answer("저장된 답변을 다시 보고 싶어요.", List.of()))
                .thenReturn(SymptomConsultation.Reply.text(expectedReply));

        // 실제 사용자와 같은 경로로 질문을 보낸다. 202는 질문 접수가 끝났다는 뜻이다.
        mvc.perform(post(roomUrl + "/messages")
                        .cookie(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {
                              "mode": "SYMPTOM",
                              "text": "저장된 답변을 다시 보고 싶어요.",
                              "clientMessageId": "reply-history-01"
                            }
                            """))
                .andExpect(status().isAccepted());


        // 답변은 별도 스레드에서 저장하므로, 최대 5초 동안 상세 API를 다시 조회한다.
        // 기대한 답변이 보이면 5초를 채우지 않고 바로 통과한다.
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            mvc.perform(get(roomUrl).cookie(owner))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.title").value("증상과 의약품 상담"))
                    .andExpect(jsonPath("$.messages.length()").value(2))
                    .andExpect(jsonPath("$.messages[0].role").value("USER"))
                    .andExpect(jsonPath("$.messages[1].role").value("ASSISTANT"))
                    .andExpect(jsonPath("$.messages[0].jobId").value(1))
                    .andExpect(jsonPath("$.messages[1].jobId").value(1))
                    .andExpect(jsonPath("$.messages[1].text").value(expectedReply));
        });
    }

    @Test
    void reconnectsAfterFailureAndRestoresTerminalState() throws Exception {
        Cookie owner = consumerSession("reply-failure");
        long id = createConversation(owner);
        String url = "/api/v1/ai/conversations/" + id;
        when(symptoms.answer("질문", List.of())).thenThrow(new IllegalStateException("모델 호출 실패"));
        mvc.perform(post(url + "/messages").cookie(owner).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"mode":"SYMPTOM","text":"질문","clientMessageId":"fail-1"}
                                """))
                .andExpect(status().isAccepted());

        // Last-Event-ID가 있는 재연결도 스트림을 열고, 종료 상태는 기존 상세 API에서 복원한다.
        mvc.perform(get(url + "/events").cookie(owner).header("Last-Event-ID", "previous-event")
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isOk()).andExpect(request().asyncStarted());
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
                mvc.perform(get(url).cookie(owner)).andExpect(status().isOk())
                        .andExpect(jsonPath("$.messages.length()").value(1))
                        .andExpect(jsonPath("$.messages[0].jobId").value(1))
                        .andExpect(jsonPath("$.messages[0].replyErrorCode").value("AI_JOB_FAILED")));
        assertThat(consultationService.tryStartReply(id, 1)).isFalse();
        assertThat(consultationService.saveFinalReply(id, 1, "중복 완료", List.of())).isFalse();
    }

    // 같은 작업의 최종 답변을 두 번 저장해도 첫 답변 한 건만 이력에 남는지 확인한다.
    @Test
    @Transactional
    void savesFinalReplyOnlyOnceForSameJob() throws Exception {
        Cookie owner = consumerSession("reply-duplicate");
        long conversationId = createConversation(owner);
        String roomUrl = "/api/v1/ai/conversations/" + conversationId;

        // 질문은 한 번만 접수하고, 서버가 실제로 발급한 jobId를 사용한다.
        var response = mvc.perform(post(roomUrl + "/messages")
                        .cookie(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {
                              "mode": "SYMPTOM",
                              "text": "질문 하나를 보냅니다.",
                              "clientMessageId": "duplicate-reply-01"
                            }
                            """))
                .andExpect(status().isAccepted())
                .andReturn().getResponse();

        long jobId = objectMapper.readTree(response.getContentAsByteArray())
                .required("jobId").asLong();

        // 두 번째에 다른 문구를 전달해 중복 추가뿐 아니라 기존 답변을 덮어쓰는 경우도 잡는다.
        var cards = List.of(
                new ConsultationCard(83L, "첫 품목", "효능 가", "식약처", "url-a", null, null, null),
                new ConsultationCard(19L, "두 번째 품목", "효능 나", "식약처", "url-b", "주의 원문", null, null));
        assertThat(consultationService.saveFinalReply(conversationId, jobId, "첫 번째 답변", cards))
                .isTrue();
        assertThat(consultationService.saveFinalReply(conversationId, jobId, "재시도 답변", List.of()))
                .isFalse();

        // 다음 질문은 같은 방의 두 후보만 같은 순서로 본다. 더 이른 시점이나 다른 방은 제외한다.
        assertThat(consultationService.historyBefore(conversationId, 3).getLast().candidates())
                .extracting(candidate -> candidate.productId()).containsExactly(83L, 19L);
        assertThat(consultationService.historyBefore(conversationId, 2)).hasSize(1);
        assertThat(consultationService.historyBefore(createConversation(owner), 3)).isEmpty();

        // 상세 이력에는 사용자 질문 한 건과 처음 저장한 AI 답변 한 건만 있어야 한다.
        mvc.perform(get(roomUrl).cookie(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.results.length()").value(2))
                .andExpect(jsonPath("$.results[0].productId").value(83))
                .andExpect(jsonPath("$.results[1].productId").value(19))
                .andExpect(jsonPath("$.results[1].messageId").value(2))
                .andExpect(jsonPath("$.results[1].precautions").value("주의 원문"))
                .andExpect(jsonPath("$.messages.length()").value(2))
                .andExpect(jsonPath("$.messages[0].role").value("USER"))
                .andExpect(jsonPath("$.messages[1].role").value("ASSISTANT"))
                .andExpect(jsonPath("$.messages[1].text").value("첫 번째 답변"));
    }

    // 첫 호출이 저장한 replyStarted를 다음 트랜잭션이 읽어 같은 작업의 재시작을 막는지 확인한다.
    @Test
    void rejectsSecondStartAfterReplyStartedIsCommitted() throws Exception {
        Cookie owner = consumerSession("reply-start");
        long conversationId = createConversation(owner);
        long jobId = 1L;

        // 메시지 POST를 호출하면 비동기 워커가 먼저 작업을 시작할 수 있다.
        // 테스트가 첫 호출을 직접 실행하도록, 시작 전 USER 메시지 한 건만 H2에 준비한다.
        String history = """
            [{
              "messageId": 1,
              "jobId": 1,
              "role": "USER",
              "text": "질문입니다.",
              "createdAt": "2026-12-19T09:00:00+09:00"
            }]
            """;
        seedHistory(conversationId, history);

        // 첫 호출은 작업을 시작하고, 서비스 메서드가 반환될 때 변경이 커밋된다.
        assertThat(consultationService.tryStartReply(conversationId, jobId)).isTrue();

        // 별도 DB 조회로 해당 USER 메시지에 실제 boolean 값 true가 저장됐는지 확인한다.
        String savedHistory = jdbc.queryForObject(
                "SELECT messages FROM ai_conversations WHERE id = ?",
                String.class, conversationId);
        var question = objectMapper.readTree(savedHistory).get(0);
        assertThat(question.required("role").asString()).isEqualTo("USER");
        assertThat(question.required("replyStarted").isBoolean()).isTrue();
        assertThat(question.required("replyStarted").asBoolean()).isTrue();

        // ASSISTANT 답변이 아직 없는 상태에서도, 저장된 시작 표시만으로 중복 실행을 거절한다.
        assertThat(consultationService.tryStartReply(conversationId, jobId)).isFalse();
    }

    // 로그인 쿠키가 없으면 메시지 전송과 SSE 구독 모두 401로 거절한다.
    @Test
    void rejectsAnonymousMessageAndEventRequests() throws Exception {
        String roomUrl = "/api/v1/ai/conversations/1";

        // 유효한 CSRF 토큰을 넣어 로그인 쿠키 누락만 검사한다.
        mvc.perform(post(roomUrl + "/messages")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"mode":"SYMPTOM","text":"첫 질문","clientMessageId":"anon-01"}
                            """))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));

        mvc.perform(get(roomUrl + "/events")
                        .accept(MediaType.TEXT_EVENT_STREAM, MediaType.APPLICATION_JSON))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"))
                .andExpect(jsonPath("$.message").isNotEmpty())
                // 로그인 누락은 특정 입력 필드의 오류가 아니므로 빈 객체를 반환한다.
                .andExpect(jsonPath("$.fieldErrors").isMap())
                .andExpect(jsonPath("$.fieldErrors").isEmpty())
                .andExpect(jsonPath("$.requestId").isString())
                .andExpect(jsonPath("$.requestId").isNotEmpty())
                .andExpect(request().asyncNotStarted());
    }

    // 인증된 소비자라도 존재하지 않는 상담방에는 질문을 보내거나 구독할 수 없다.
    @Test
    @Transactional
    void returnsNotFoundForMessageAndEventsInMissingRoom() throws Exception {
        Cookie owner = consumerSession("missing-room");
        String roomUrl = "/api/v1/ai/conversations/" + Long.MAX_VALUE;

        // 정상 세션과 본문을 사용해 상담방 조회까지 도달시킨다.
        mvc.perform(post(roomUrl + "/messages")
                        .cookie(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"mode":"SYMPTOM","text":"첫 질문","clientMessageId":"missing-01"}
                            """))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("CONVERSATION_NOT_FOUND"));

        // HTTP 상태와 업무 오류 코드를 함께 검사해 URL 매핑 누락으로 인한 404도 구분한다.
        mvc.perform(get(roomUrl + "/events")
                        .cookie(owner)
                        .accept(MediaType.TEXT_EVENT_STREAM, MediaType.APPLICATION_JSON))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("CONVERSATION_NOT_FOUND"))
                .andExpect(request().asyncNotStarted());
    }

    // 공백뿐인 질문은 입력 오류로 거절하고 상담 이력을 비워 둔다.
    @Test
    @Transactional
    void rejectsBlankMessageWithoutSavingIt() throws Exception {
        Cookie owner = consumerSession("blank-message");
        long conversationId = createConversation(owner);
        String roomUrl = "/api/v1/ai/conversations/" + conversationId;

        // 나머지 필드는 정상으로 두고 text의 @NotBlank 검증만 확인한다.
        mvc.perform(post(roomUrl + "/messages")
                        .cookie(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"mode":"SYMPTOM","text":"   ","clientMessageId":"blank-01"}
                            """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("COMMON_001"))
                .andExpect(jsonPath("$.message").isNotEmpty())
                // 프론트가 text 입력란에 오류를 표시할 수 있도록 필드별 사유를 제공한다.
                .andExpect(jsonPath("$.fieldErrors.text").isString())
                .andExpect(jsonPath("$.fieldErrors.text").isNotEmpty())
                // 오류가 발생한 요청을 식별할 수 있어야 한다.
                .andExpect(jsonPath("$.requestId").isString())
                .andExpect(jsonPath("$.requestId").isNotEmpty());

        // 400 응답을 반환했더라도 잘못된 질문이 DB에 남았다면 테스트가 실패해야 한다.
        mvc.perform(get(roomUrl).cookie(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages").isEmpty());
    }
}

