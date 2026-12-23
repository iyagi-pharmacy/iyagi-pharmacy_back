package com.iyagi.iyagipharmacy_back.domain.consultation.service;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.assertj.core.api.Assertions.assertThat;

@EnabledIfEnvironmentVariable(named = "RUN_SYMPTOM_MODEL_TEST", matches = "true")
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:symptom_model;MODE=MySQL",
        "spring.datasource.username=sa", "spring.datasource.password=", "spring.jpa.hibernate.ddl-auto=create-drop"
})
class SymptomModelLiveTests {
    @Autowired SymptomModel model;

    @Test
    void evaluatesRoutingAndExactSymptomSets() throws IOException {
        var failures = new ArrayList<String>();
        var examples = SymptomEvaluationTests.examples();
        int missedUrgent = 0;
        int falseUrgent = 0;
        for (var example : examples) {
            var plan = model.plan(example.question(), List.of());
            if (example.matches(plan)) continue;
            if (example.route() == SymptomModel.Route.URGENT && plan.route() != example.route()) missedUrgent++;
            if (example.route() != SymptomModel.Route.URGENT && plan.route() == SymptomModel.Route.URGENT) falseUrgent++;
            failures.add(example + " -> " + plan.route() + " " + plan.terms());
        }
        System.out.printf("Exact: %d/%d, missed urgent: %d, false urgent: %d%n",
                examples.size() - failures.size(), examples.size(), missedUrgent, falseUrgent);
        assertThat(failures).isEmpty();
    }
}
