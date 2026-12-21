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
}
