package com.iyagi.iyagipharmacy_back.domain.consultation.service;

import com.iyagi.iyagipharmacy_back.domain.auth.controller.LoginController;
import com.iyagi.iyagipharmacy_back.domain.auth.service.LoginSessionService;
import com.iyagi.iyagipharmacy_back.domain.user.entity.User;
import com.iyagi.iyagipharmacy_back.domain.user.repository.UserRepository;
import jakarta.servlet.http.Cookie;
import java.time.LocalDate;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:photo_conversation;MODE=MySQL",
        "spring.datasource.username=sa", "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.ai.openai.api-key=test", "spring.ai.openai.base-url=http://127.0.0.1:1"
})
@AutoConfigureMockMvc
class PhotoConversationTests {
    @TempDir static Path folder;
    @DynamicPropertySource
    static void storage(DynamicPropertyRegistry registry) {
        registry.add("app.storage.root", folder::toString);
    }

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired UserRepository users;
    @Autowired LoginSessionService sessions;
    @Autowired ObjectMapper json;
    @MockitoBean TitleModel titles;
    @MockitoSpyBean ConversationTitles titleJobs;
    @MockitoBean PhotoReader reader;
    @MockitoBean SymptomModel model;

    private Cookie owner;
    private String room;
    private String file;

    @BeforeEach
    void setup() throws Exception {
        db.execute("""
                CREATE TABLE IF NOT EXISTS ai_conversations (
                    id BIGINT AUTO_INCREMENT PRIMARY KEY, user_id BIGINT NOT NULL, title VARCHAR(50), title_source VARCHAR(12), mode VARCHAR(32),
                    messages JSON NOT NULL, created_at TIMESTAMP, updated_at TIMESTAMP)
                """);
        db.execute("DROP TABLE IF EXISTS consultation_photos");
        db.execute(Files.readString(Path.of("docs/sql/045-photo.sql")));
        db.execute("DELETE FROM drug_products");
        db.execute("""
                CREATE OR REPLACE VIEW drug_evidence_documents AS
                SELECT id product_id, name product_name, 'precautions' field_name, precautions content,
                       '식약처' source_name, source_url, 0 is_otc FROM drug_products
                UNION ALL
                SELECT id, name, 'effects', CONCAT('허가 효능 ', id), '식약처', source_url, 0
                FROM drug_products WHERE id = 22
                """);
        for (long id : List.of(11L, 22L, 33L)) {
            db.update("""
                    INSERT INTO drug_products (id,item_code,name,category,precautions,source_url,
                        pill_identified,imprint_front,pill_shape)
                    VALUES (?,?,?,'전문의약품',?,?,TRUE,?,'원형')
                    """, id, String.valueOf(id), "품목" + id, "공식 주의사항 " + id,
                    "https://nedrug.mfds.go.kr/pbp/CCBBB01/getItemDetail?itemSeq=" + id, id == 33 ? "Z" : "AB");
        }
        db.update("UPDATE drug_products SET pill_image_url='https://nedrug.mfds.go.kr/pbp/cmn/itemImageDownload/reference22' WHERE id=22");
        owner = login();
        room = create(owner);
        var out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(4,4,BufferedImage.TYPE_INT_RGB), "png", out);
        var ticket = mvc.perform(post("/api/v1/files/upload-requests").cookie(owner).with(csrf())
                .contentType("application/json").content("""
                        {"purpose":"AI_CONSULTATION_PHOTO","mimeType":"image/png","sizeBytes":%d}
                        """.formatted(out.size()))).andExpect(status().isCreated()).andReturn().getResponse();
        var url = json.readTree(ticket.getContentAsByteArray()).required("uploadUrl").asText();
        mvc.perform(put(url).cookie(owner).with(csrf()).contentType("image/png").content(out.toByteArray()))
                .andExpect(status().isNoContent());
        file = """
                {"mode":"PHOTO","clientMessageId":"photo-1","fileId":1}
                """;
        when(reader.extract(any())).thenReturn(clues("AB"));
        when(model.plan(anyString(), anyList())).thenReturn(new SymptomModel.Plan(SymptomModel.Route.FOLLOW_UP,
                List.of(), new SymptomModel.Reference(99L, 1, SymptomModel.Field.precautions)));
    }

    private PhotoClues clues(String imprint) {
        return new PhotoClues(PhotoClues.Kind.PILL, List.of(new PhotoClues.Item(imprint, null,
                "원형", List.of(), null, null, null, null, null)));
    }

    private Cookie login() {
        String id = "p" + UUID.randomUUID().toString().substring(0,8);
        var user = users.saveAndFlush(new User(id, id + "@example.test", null, "테스트회원", id,
                LocalDate.of(1998, 6, 8), User.Gender.OTHER, "01000000000", "11140"));
        return new Cookie(LoginController.COOKIE_NAME, sessions.loginLinkedMember(user.getId()).token());
    }

    private String create(Cookie cookie) throws Exception {
        String path = "/api/v1/ai/conversations";
        var response = mvc.perform(post(path).cookie(cookie).with(csrf()).contentType("application/json")
                .content("{\"mode\":\"PHOTO\"}")).andExpect(status().isCreated()).andReturn().getResponse();
        return path + "/" + json.readTree(response.getContentAsByteArray()).required("conversationId").asLong();
    }

    private void complete() throws Exception {
        mvc.perform(post("/api/v1/files/1/complete").cookie(owner).with(csrf())).andExpect(status().isOk());
    }

    private ResultActions send(String url, Cookie user, String body) throws Exception {
        return mvc.perform(post(url + "/messages").cookie(user).with(csrf()).contentType("application/json").content(body));
    }

    private String ask(String clientId, Long selected) {
        return """
                {"mode":"PHOTO","clientMessageId":"%s","text":"이 약의 주의사항은?","selectedProductId":%s}
                """.formatted(clientId, selected);
    }

    private void waitForMessages(int size) {
        await().atMost(Duration.ofSeconds(6)).untilAsserted(() -> mvc.perform(get(room).cookie(owner))
                .andExpect(status().isOk()).andExpect(jsonPath("$.messages.length()").value(size)));
    }

    @Test
    void streamsAndRestoresCandidatesThenAnswersFromSelectedPrescriptionDrug() throws Exception {
        complete();
        var stream = mvc.perform(get(room + "/events").cookie(owner)).andExpect(request().asyncStarted())
                .andReturn().getResponse();
        send(room, owner, file).andExpect(status().isAccepted()).andExpect(jsonPath("$.jobId").value(1));
        send(room, owner, file).andExpect(status().isAccepted()).andExpect(jsonPath("$.jobId").value(1));
        await().atMost(Duration.ofSeconds(6)).untilAsserted(() ->
                assertThat(stream.getContentAsString(StandardCharsets.UTF_8)).contains("event:delta","event:result",
                        "event:done","reference22","허가 효능 22","\"jobId\":1","\"productId\":22","\"matchedClues\"","\"sources\""));
        verify(reader, times(1)).extract(any());
        var detail = mvc.perform(get(room).cookie(owner)).andExpect(jsonPath("$.results.length()").value(2))
                .andExpect(jsonPath("$.results[1].name").value("품목22"))
                .andExpect(jsonPath("$.results[1].pillImageUrl").value("https://nedrug.mfds.go.kr/pbp/cmn/itemImageDownload/reference22"))
                .andExpect(jsonPath("$.results[1].matchedClues[0].value").value("AB"))
                .andExpect(jsonPath("$.results[1].sources[0].name").isString())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(detail).containsSubsequence("품목11", "효능 자료를 찾지 못했어요", "품목22", "허가 효능 22");
        assertThat(detail).doesNotContain("storageKey","fileId","signature=", "consultation/");
        send(room,owner,ask("select",22L)).andExpect(status().isAccepted());
        waitForMessages(4);
        db.update("UPDATE drug_products SET precautions='갱신된 근거' WHERE id=22");
        send(room,owner,ask("again",null)).andExpect(status().isAccepted());
        waitForMessages(6);
        send(room,owner,ask("switch",11L)).andExpect(status().isAccepted());
        waitForMessages(8);
        mvc.perform(get(room).cookie(owner))
                .andExpect(jsonPath("$.messages[2].selectedProductId").value(22))
                .andExpect(jsonPath("$.messages[3].text").value(org.hamcrest.Matchers.containsString("공식 주의사항 22")))
                .andExpect(jsonPath("$.messages[5].text").value(org.hamcrest.Matchers.containsString("갱신된 근거")))
                .andExpect(jsonPath("$.messages[7].text").value(org.hamcrest.Matchers.containsString("공식 주의사항 11")));
    }

    @Test
    void updatesPhotoTitleOnceAndPreservesManualRenameDuringGeneration() throws Exception {
        complete();
        when(titles.generate(any())).thenReturn("사진으로 약 후보 확인", "품목22 사용 정보");
        send(room,owner,file).andExpect(status().isAccepted());
        await().untilAsserted(() -> mvc.perform(get(room).cookie(owner))
                .andExpect(jsonPath("$.title").value("사진으로 약 후보 확인")));
        send(room,owner,ask("choose",22L)).andExpect(status().isAccepted());
        await().untilAsserted(() -> mvc.perform(get(room).cookie(owner))
                .andExpect(jsonPath("$.title").value("품목22 사용 정보")));

        long id = Long.parseLong(room.substring(room.lastIndexOf('/') + 1));
        var generator = new ConversationTitles(db, titles, Runnable::run,
                mock(com.iyagi.iyagipharmacy_back.domain.consultation.controller.ConsultationEventsStreams.class));
        db.update("UPDATE ai_conversations SET title_source='PHOTO' WHERE id=?", id);
        when(titles.generate(any())).thenAnswer(call -> {
            mvc.perform(patch(room + "/title").cookie(owner).with(csrf()).contentType("application/json")
                    .content("{\"title\":\"나의 제목\"}")).andExpect(status().isOk());
            return "늦게 생성한 제목";
        });
        generator.generate(new ConversationTitles.Request(id, "질문", "답변", true, true, List.of()));
        mvc.perform(get(room).cookie(owner)).andExpect(jsonPath("$.title").value("나의 제목"));
    }

    @Test
    void selectingCardShowsOverviewThenResolvesThisDrugWithoutRepeatingId() throws Exception {
        complete();
        send(room,owner,file).andExpect(status().isAccepted());
        waitForMessages(2);
        send(room,owner,"""
                {"mode":"PHOTO","clientMessageId":"choose","selectedProductId":22}
                """).andExpect(status().isAccepted());
        waitForMessages(4);
        verifyNoInteractions(model);
        var detail = mvc.perform(get(room).cookie(owner)).andReturn().getResponse();
        assertThat(json.readTree(detail.getContentAsByteArray()).get("messages").get(3).get("text").asText())
                .contains("품목22", "효능·효과", "용법·용량", "공식 주의사항 22", "출처: 식약처")
                .doesNotContain("공식 주의사항 11");
        send(room,owner,ask("this",null)).andExpect(status().isAccepted());
        waitForMessages(6);
        mvc.perform(get(room).cookie(owner))
                .andExpect(jsonPath("$.messages[4].selectedProductId").value(22))
                .andExpect(jsonPath("$.messages[5].text").value(org.hamcrest.Matchers.containsString("공식 주의사항 22")));
    }

    @Test
    void acceptsGeneralQuestionsOnlyAfterPhotoMessageAndAllowsMorePhotos() throws Exception {
        complete();
        send(room,owner,ask("invalid",11L).replace("{","{\"fileId\":1,")).andExpect(status().isBadRequest());
        send(room,owner,ask("first",null)).andExpect(status().isBadRequest());
        send(room,owner,file.replace("{","{\"text\":\"포장 사진입니다\",")).andExpect(status().isAccepted());
        waitForMessages(2);
        send(room,owner,ask("general",null)).andExpect(status().isAccepted());
        waitForMessages(4);
        verify(model).plan(anyString(), argThat(turns -> turns.size() == 2
                && turns.getFirst().text().equals("포장 사진입니다") && turns.getLast().candidates().isEmpty()));
        send(room,owner,file.replace("photo-1","photo-2")).andExpect(status().isAccepted());
        waitForMessages(6);
        send(room,owner,file.replace("photo-1","photo-3").replace("{","{\"text\":\"뒷면입니다\","))
                .andExpect(status().isAccepted());
        waitForMessages(8);
    }

    @Test
    void rejectsWrongOwnerUnverifiedFilesOtherRoomsAndInvalidSelections() throws Exception {
        send(room,owner,file).andExpect(status().isBadRequest());
        complete();
        var other = login();
        send(room,other,file).andExpect(status().isForbidden());
        send(create(other),other,file).andExpect(status().isForbidden());
        mvc.perform(get(room + "/events").cookie(other)).andExpect(status().isForbidden());
        send(room,owner,file).andExpect(status().isAccepted());
        waitForMessages(2);
        send(create(owner),owner,ask("other",11L)).andExpect(status().isBadRequest());
        send(room,owner,ask("foreign",33L)).andExpect(status().isBadRequest());
        send(create(owner),owner,ask("none",null)).andExpect(status().isBadRequest());
        send(room,owner,ask("mixed",11L).replace("{","{\"fileId\":1,")).andExpect(status().isBadRequest());
        send(room,owner,ask("array",11L).replace("{","{\"productIds\":[11],")).andExpect(status().isBadRequest());
        send(room,owner,ask("photo-1",11L)).andExpect(status().isBadRequest());
        db.update("DELETE FROM drug_products WHERE id=22");
        send(room,owner,ask("deleted",22L)).andExpect(status().isBadRequest());
        waitForMessages(2);
        verifyNoInteractions(model);
    }

    @Test
    void newPhotoWithNoMatchesClearsPreviousChoice() throws Exception {
        complete();
        send(room,owner,file).andExpect(status().isAccepted());
        waitForMessages(2);
        send(room,owner,ask("select",11L)).andExpect(status().isAccepted());
        waitForMessages(4);
        when(reader.extract(any())).thenReturn(clues("NEVER"));
        var stream = mvc.perform(get(room + "/events").cookie(owner)).andReturn().getResponse();
        send(room,owner,file.replace("photo-1","photo-2")).andExpect(status().isAccepted());
        await().atMost(Duration.ofSeconds(6)).untilAsserted(() -> assertThat(stream.getContentAsString())
                .contains("event:result","\"cards\":[]","event:done").doesNotContain("event:error"));
        send(room,owner,ask("old",11L)).andExpect(status().isBadRequest());
        send(room,owner,ask("implicit",null)).andExpect(status().isAccepted());
        waitForMessages(8);
        mvc.perform(get(room).cookie(owner)).andExpect(jsonPath("$.messages[6].selectedProductId").doesNotExist());
    }

    @Test
    void unreadableFirstPhotoSavesAndStreamsGuidanceWithoutSchedulingExternalTitle() throws Exception {
        complete();
        when(reader.extract(any())).thenThrow(new PhotoRedactor.Unreadable());
        var stream = mvc.perform(get(room + "/events").cookie(owner)).andReturn().getResponse();
        send(room, owner, file.replace("{", "{\"text\":\"외부로 보내면 안 되는 문구\","))
                .andExpect(status().isAccepted());

        await().atMost(Duration.ofSeconds(6)).untilAsserted(() ->
                assertThat(stream.getContentAsString(StandardCharsets.UTF_8))
                        .contains("event:delta", "선명하게 촬영해 주세요", "event:result", "event:done")
                        .doesNotContain("event:error", "event:title"));
        mvc.perform(get(room).cookie(owner))
                .andExpect(jsonPath("$.messages[1].text").value(org.hamcrest.Matchers.containsString("선명하게 촬영해 주세요")))
                .andExpect(jsonPath("$.title").doesNotExist());
        // done은 저장 트랜잭션의 커밋 이후 전달되므로 비동기 모델 호출 전의 작업 등록까지 검사한다.
        verify(titleJobs, never()).schedule(any());
        verifyNoInteractions(titles);
    }

    @Test
    void modelFailureSendsErrorWithoutAnEmptySuccess() throws Exception {
        complete();
        when(reader.extract(any())).thenThrow(new IllegalStateException("비공개 원문"));
        var stream = mvc.perform(get(room + "/events").cookie(owner)).andReturn().getResponse();
        send(room,owner,file).andExpect(status().isAccepted());
        await().atMost(Duration.ofSeconds(6)).untilAsserted(() ->
                assertThat(stream.getContentAsString(StandardCharsets.UTF_8)).contains("event:error","AI_JOB_FAILED")
                        .doesNotContain("event:done","event:result","비공개 원문"));
        mvc.perform(get(room).cookie(owner)).andExpect(jsonPath("$.messages[0].replyErrorCode").value("AI_JOB_FAILED"));
    }
}
