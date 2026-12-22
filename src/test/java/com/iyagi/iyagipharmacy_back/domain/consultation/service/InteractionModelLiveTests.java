package com.iyagi.iyagipharmacy_back.domain.consultation.service;

import com.iyagi.iyagipharmacy_back.domain.drug.dto.InteractionResult;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.assertj.core.api.Assertions.assertThat;

@EnabledIfEnvironmentVariable(named = "RUN_DUR_MODEL_TEST", matches = "true")
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:interaction_model;MODE=MySQL",
        "spring.datasource.username=sa", "spring.datasource.password=", "spring.jpa.hibernate.ddl-auto=create-drop"
})
class InteractionModelLiveTests {
    @Autowired InteractionConsultation interactions;

    @Test
    void explainsTheStoredEvidenceWithoutChangingTheDecision() {
        var result = new InteractionResult(InteractionResult.Result.RULE_MATCHED, "테스트용 금기 근거",
                List.of(new InteractionResult.Source("식약처 DUR 품목정보", "https://www.data.go.kr/data/15059486/openapi.do")),
                LocalDate.of(2026, 12, 22));
        var context = new InteractionConsultation.Context(List.of(11L, 22L), result, true);
        var reply = interactions.answer("두 약을 같이 먹으면 안 되는 이유가 뭐야?", context);
        assertThat(String.join("", reply.chunks())).contains(result.reason());
        assertThat(reply.cards()).hasSize(1);
        assertThat(reply.cards().getFirst().result()).isEqualTo(result.result());
    }
}
