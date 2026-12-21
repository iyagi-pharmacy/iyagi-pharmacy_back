package com.iyagi.iyagipharmacy_back.domain.consultation.service;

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
        assertThat(adapter.plan(question).terms()).containsExactly("기침");
        assertThat(adapter.select(question, List.of(new SymptomModel.Passage(1, "효능 원문"))).matches())
                .containsExactly(new SymptomModel.Match(1, "효능 원문"));
    }

    private ChatResponse response(String json) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(json))));
    }

    private void searchPlan() {
        when(model.plan(question)).thenReturn(new SymptomModel.Plan(SymptomModel.Route.SEARCH, List.of("기침", "인후통")));
    }

    @Test
    void sendsOnlyCandidatesAndQuotationsBackedByTheRetrievedRows() {
        searchPlan();
        var first = new SymptomEvidenceRepository.Card(31, "가", "기침 원문", "식약처", "url-a", null, null, null);
        var second = new SymptomEvidenceRepository.Card(47, "나", "인후통 원문", "식약처", "url-b", null, null, null);
        when(evidence.findCandidates("기침 인후통")).thenReturn(List.of(first, second));
        when(model.select(eq(question), anyList())).thenReturn(new SymptomModel.Selection(List.of(
                new SymptomModel.Match(1, "없는 효능"), new SymptomModel.Match(99, "없는 품목"),
                new SymptomModel.Match(2, "인후통 원문"), new SymptomModel.Match(2, "인후통 원문"))));
        var reply = symptoms.answer(question);
        assertThat(reply.cards()).containsExactly(second);
        assertThat(String.join("", reply.chunks())).contains("1. 나", "인후통 원문").doesNotContain("없는 효능");
    }

    @Test
    void returnsEmptyCardsWhenNothingMatches() {
        searchPlan();
        when(evidence.findCandidates("기침 인후통")).thenReturn(List.of());
        assertThat(symptoms.answer(question).cards()).isEmpty();
        verify(model, never()).select(anyString(), anyList());
    }

    @Test
    void asksForClarificationOrDirectsToUrgentCareBeforeSearching() {
        when(model.plan(question)).thenReturn(new SymptomModel.Plan(SymptomModel.Route.CLARIFY, List.of()),
                new SymptomModel.Plan(SymptomModel.Route.URGENT, List.of()));
        assertThat(symptoms.answer(question).chunks().getFirst()).contains("언제");
        assertThat(symptoms.answer(question).chunks().getFirst()).contains("응급");
        verifyNoInteractions(evidence);
    }

    @Test
    void propagatesLookupAndModelFailuresToTheWorker() {
        searchPlan();
        when(evidence.findCandidates(anyString())).thenThrow(new IllegalStateException("DB"));
        assertThatThrownBy(() -> symptoms.answer(question)).hasMessage("DB");
        when(model.plan(question)).thenThrow(new IllegalStateException("LLM"));
        assertThatThrownBy(() -> symptoms.answer(question)).hasMessage("LLM");
    }
}
