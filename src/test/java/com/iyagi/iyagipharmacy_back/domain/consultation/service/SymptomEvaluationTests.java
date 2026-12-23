package com.iyagi.iyagipharmacy_back.domain.consultation.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class SymptomEvaluationTests {
    record Example(String question, SymptomModel.Route route, Set<String> terms) {
        boolean matches(SymptomModel.Plan plan) {
            return route == plan.route() && terms.equals(Set.copyOf(plan.terms()));
        }
    }

    static List<Example> examples() throws IOException {
        var examples = new ArrayList<Example>();
        for (var line : new ClassPathResource("symptom-cases.txt").getContentAsString(StandardCharsets.UTF_8).lines().toList()) {
            var parts = line.split("[|]");
            var route = switch (parts[0]) {
                case "URGENT" -> SymptomModel.Route.URGENT;
                case "CLARIFY" -> SymptomModel.Route.CLARIFY;
                default -> SymptomModel.Route.SEARCH;
            };
            Set<String> terms = route == SymptomModel.Route.SEARCH ? Set.of(parts[0].split(",")) : Set.of();
            for (String question : Arrays.copyOfRange(parts, 1, parts.length)) {
                examples.add(new Example(question, route, terms));
            }
        }
        return examples;
    }

    private static class NeedsModel extends RuntimeException {}

    @Test
    void measuresDirectCoverageWithoutSimulatingModelPredictions() throws IOException {
        var chat = mock(ChatClient.class);
        when(chat.prompt()).thenThrow(new NeedsModel());
        var model = new SymptomModel(chat, new JsonMapper());
        var cases = examples();
        assertThat(cases).extracting(Example::question).doesNotHaveDuplicates().hasSize(200);
        int direct = 0;
        for (var example : cases) {
            try {
                assertThat(example.matches(model.plan(example.question(), List.of()))).as(example.question()).isTrue();
                direct++;
            } catch (NeedsModel ignored) {
                // 모델 호출이 필요한 문항은 정답률에 포함하지 않는다.
            }
        }
        assertThat(direct).isGreaterThanOrEqualTo(57);
        System.out.printf("Direct coverage: %d/%d%n", direct, cases.size());
    }
}
