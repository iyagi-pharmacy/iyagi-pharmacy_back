package com.iyagi.iyagipharmacy_back.domain.consultation.service;

import com.iyagi.iyagipharmacy_back.domain.consultation.dto.ConsultationCard;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class SymptomConsultationTests {
    private final SymptomModel model = mock(SymptomModel.class);
    private final SymptomEvidenceRepository evidence = mock(SymptomEvidenceRepository.class);
    private final SymptomConsultation symptoms = new SymptomConsultation(model, evidence);
    private final String question = "목이 아프고 기침이 나요.";

    @Test
    void decodesStructuredModelResponsesThroughSpringAi() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.getOptions()).thenReturn(ChatOptions.builder().build());
        when(chatModel.call(any(Prompt.class))).thenReturn(
                response("{\"route\":\"SEARCH\",\"terms\":[\"기침\"]}"),
                response("{\"matches\":[{\"number\":1,\"quote\":\"효능 원문\"}]}"));
        var adapter = new SymptomModel(ChatClient.builder(chatModel).build(), new JsonMapper());
        assertThat(adapter.plan(question, List.of()).terms()).containsExactly("기침");
        assertThat(adapter.select(question, List.of(new SymptomModel.Passage(1, "효능 원문")), List.of()).matches())
                .containsExactly(new SymptomModel.Match(1, "효능 원문"));
    }

    private ChatResponse response(String json) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(json))));
    }

    @Test
    void resolvesTheSecondSavedCandidateAndReadsOnlyItsCurrentPrecautions() {
        String followUp = "두 번째 후보의 주의사항은?";
        var history = List.of(new ConversationTurn(6, "ASSISTANT", "후보 목록", List.of(
                new ConversationTurn.Candidate(83L, "첫 품목"), new ConversationTurn.Candidate(19L, "두 번째 품목"))));
        var ref = new SymptomModel.Reference(6L, 2, SymptomModel.Field.precautions);
        when(model.plan(followUp, history)).thenReturn(new SymptomModel.Plan(SymptomModel.Route.FOLLOW_UP, List.of(), ref));
        when(evidence.findDocument(19, "precautions")).thenReturn(java.util.Optional.of(
                new SymptomEvidenceRepository.Document("두 번째 품목", "갱신된 주의사항", "식약처", "url-b")));
        assertThat(symptoms.answer(followUp, history).chunks().getFirst()).contains("두 번째 품목", "갱신된 주의사항", "url-b");
        verify(evidence).findDocument(19, "precautions");
        verifyNoMoreInteractions(evidence);
    }

    @Test
    void asksForClarificationWhenTheReferencedListIsOutsideThisHistory() {
        var ref = new SymptomModel.Reference(6L, 2, SymptomModel.Field.precautions);
        when(model.plan(question, List.of())).thenReturn(new SymptomModel.Plan(SymptomModel.Route.FOLLOW_UP, List.of(), ref));
        assertThat(symptoms.answer(question, List.of()).chunks().getFirst()).contains("후보 번호");
        verifyNoInteractions(evidence);
    }

    private void searchPlan() {
        when(model.plan(question, List.of())).thenReturn(new SymptomModel.Plan(SymptomModel.Route.SEARCH, List.of("기침", "인후통"), null));
    }

    @Test
    void sendsOnlyCandidatesAndQuotationsBackedByTheRetrievedRows() {
        searchPlan();
        var first = new ConsultationCard(31L, "가", "기침 원문", "식약처", "url-a", null, null, null);
        var second = new ConsultationCard(47L, "나", "인후통 원문", "식약처", "url-b", null, null, null);
        when(evidence.findCandidates("기침 인후통")).thenReturn(List.of(first, second));
        when(model.select(eq(question), anyList(), anyList())).thenReturn(new SymptomModel.Selection(List.of(
                new SymptomModel.Match(1, "없는 효능"), new SymptomModel.Match(99, "없는 품목"),
                new SymptomModel.Match(2, "인후통 원문"), new SymptomModel.Match(2, "인후통 원문"))));
        var reply = symptoms.answer(question, List.of());
        assertThat(reply.cards()).containsExactly(second);
        assertThat(String.join("", reply.chunks())).contains("1. 나", "인후통 원문").doesNotContain("없는 효능");
    }

    @Test
    void returnsEmptyCardsWhenNothingMatches() {
        searchPlan();
        when(evidence.findCandidates("기침 인후통")).thenReturn(List.of());
        assertThat(symptoms.answer(question, List.of()).cards()).isEmpty();
        verify(model, never()).select(anyString(), anyList(), anyList());
    }

    @Test
    void asksForClarificationOrDirectsToUrgentCareBeforeSearching() {
        when(model.plan(question, List.of())).thenReturn(new SymptomModel.Plan(SymptomModel.Route.CLARIFY, List.of(), null),
                new SymptomModel.Plan(SymptomModel.Route.URGENT, List.of(), null));
        assertThat(symptoms.answer(question, List.of()).chunks().getFirst()).contains("언제");
        assertThat(symptoms.answer(question, List.of()).chunks().getFirst()).contains("응급");
        verifyNoInteractions(evidence);
    }

    @Test
    void propagatesLookupAndModelFailuresToTheWorker() {
        searchPlan();
        when(evidence.findCandidates(anyString())).thenThrow(new IllegalStateException("DB"));
        assertThatThrownBy(() -> symptoms.answer(question, List.of())).hasMessage("DB");
        when(model.plan(question, List.of())).thenThrow(new IllegalStateException("LLM"));
        assertThatThrownBy(() -> symptoms.answer(question, List.of())).hasMessage("LLM");
    }

    @Test
    void selectsOnlyOfficialPassagesAndKeepsWarningContext() {
        var summary = new DrugSummary();
        var doc = new SymptomEvidenceRepository.Document("품목", """
                <p>사용상의주의사항</p>
                1. 다음 환자에게는 투여하지 말 것
                1) 조건 A &gt; 30
                2) 조건 B
                3. 이상반응
                <p>보고된 반응입니다.</p>
                <tbody><tr><td colspan="5"><p>표의 통계 99%</p></td></tr></tbody>
                4. 일반적 주의
                다른 설명
                """, "식약처", "official-url");
        summary.add(SymptomModel.Field.adverseEffects, doc, true);
        summary.add(SymptomModel.Field.precautions, doc, false);
        when(model.summarize(eq("기본 정보"), anyList())).thenReturn(
                new SymptomModel.Summary(List.of(1, 2, 2, 888)));
        assertThat(summary.render("품목", "기본 정보", model, true))
                .contains("주요 부작용", "보고된 반응입니다.", "다음 환자에게는 투여하지 말 것 — 조건 A > 30",
                        "출처: 식약처 official-url")
                .doesNotContain("조건 B", "다른 설명", "사용상의주의사항", "<tbody", "<p>", "99%", "&gt;")
                .containsOnlyOnce("조건 A");
        verify(model).summarize(anyString(), argThat(items -> items.size() == 4));
    }

    @Test
    void overviewFillsMissingFieldsFromLongOfficialTextWithoutDroppingExceptions() {
        var selected = new PhotoSelection.Selected(22L, "시험품목", 7L);
        var effects = "이 약은 시험 증상의 완화에 사용합니다. 다만, 대상에서 제외되는 경우가 있습니다. ";
        var directions = "공식 용법에서 명시한 대상과 조건을 함께 안내합니다. " + "대상별 조건을 확인합니다. ".repeat(7)
                + "단, 해당 조건에서는 복용하지 않습니다.";
        when(evidence.findSelectedDocument(22, "effects")).thenReturn(java.util.Optional.of(
                new SymptomEvidenceRepository.Document("시험품목", effects + "추가 설명입니다. ".repeat(40), "식약처", "url")));
        when(evidence.findSelectedDocument(22, "directions")).thenReturn(java.util.Optional.of(
                new SymptomEvidenceRepository.Document("시험품목", directions, "식약처", "url")));
        when(model.summarize(anyString(), anyList())).thenReturn(new SymptomModel.Summary(List.of(1, 999)));
        var reply = symptoms.answerSelected("이 약의 기본 정보를 알려주세요.", selected);
        assertThat(reply.chunks().getFirst()).contains("시험품목", effects.strip(), directions, "출처: 식약처 url",
                "해당 항목의 공식 자료가 제공되지 않았어요.").doesNotContain("공식 원문을 확인해 주세요.", "추가 설명입니다.");
    }

    @Test
    void overviewUsesOfficialSentencesOnModelFailureAndSkipsExceptionalDoses() {
        var summary = new DrugSummary();
        summary.add(SymptomModel.Field.directions, new SymptomEvidenceRepository.Document("품목",
                "과량 투여 시의 설명입니다.\n대상별 복용 방법입니다.", "식약처", "url"), false, true);
        summary.add(SymptomModel.Field.precautions, new SymptomEvidenceRepository.Document("품목",
                "1. 다음 환자에게는 투여하지 말 것\n1) 시험 조건에 해당하는 사람", "식약처", "url"), false, true);
        when(model.summarize(anyString(), anyList())).thenThrow(new IllegalStateException("LLM"));
        assertThat(summary.render("품목", "기본 정보", model, true))
                .contains("대상별 복용 방법입니다.", "다음 환자에게는 투여하지 말 것 — 시험 조건에 해당하는 사람")
                .doesNotContain("과량 투여", "공식 원문을 확인해 주세요.", "LLM");
    }

    @Test
    void fallsBackToShortCleanEvidenceOnSummaryFailure() {
        var summary = new DrugSummary();
        summary.add(SymptomModel.Field.directions, new SymptomEvidenceRepository.Document("품목",
                "<p>용법용량</p><p>공식 설명 &lt; 10</p><table><tr><td>수치</td></tr></table>"
                        + "추가 정보\n".repeat(200), "식약처", "source"), false);
        when(model.summarize(anyString(), anyList())).thenThrow(new IllegalStateException("LLM"));
        assertThat(summary.render("품목", "언제 먹어?", model, false))
                .contains("용법·용량", "공식 설명 < 10", "source")
                .doesNotContain("용법용량", "추가 정보", "수치", "<table", "LLM").hasSizeLessThan(500);
        verify(model).summarize(anyString(), anyList());
    }
}
