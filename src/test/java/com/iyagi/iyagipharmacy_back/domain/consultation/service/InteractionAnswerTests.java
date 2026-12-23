package com.iyagi.iyagipharmacy_back.domain.consultation.service;

import com.iyagi.iyagipharmacy_back.domain.consultation.service.InteractionEvidence.Ingredient;
import com.iyagi.iyagipharmacy_back.domain.consultation.service.InteractionEvidence.Product;
import com.iyagi.iyagipharmacy_back.domain.consultation.service.SymptomModel.Citation;
import com.iyagi.iyagipharmacy_back.domain.consultation.service.SymptomModel.Excerpt;
import com.iyagi.iyagipharmacy_back.domain.consultation.service.SymptomModel.Field;
import com.iyagi.iyagipharmacy_back.domain.consultation.service.SymptomModel.InteractionPlan;
import com.iyagi.iyagipharmacy_back.domain.consultation.service.SymptomModel.InteractionTopic;
import com.iyagi.iyagipharmacy_back.domain.drug.dto.InteractionResult;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class InteractionAnswerTests {
    private final Ingredient shared = new Ingredient("M1", "성분가", null, null, null, "공식 URL");
    private final Product first = new Product(11, "품목가", "제조사", "공식 URL", List.of(shared), List.of(
            new Excerpt(1, Field.interactions, "성분가 관련 주의 원문"),
            new Excerpt(2, Field.directions, "복용 지시"),
            new Excerpt(3, Field.precautions, "별개 주의 원문"),
            new Excerpt(4, Field.precautions, "2시간 간격으로 복용"),
            new Excerpt(5, Field.interactions, "투여를 중단한다")));
    private final Product second = new Product(22, "품목나", "제조사", "공식 URL", List.of(shared),
            List.of(new Excerpt(1, Field.effects, "효능 원문")));
    private final InteractionResult result = new InteractionResult(InteractionResult.Result.NO_RULE_FOUND,
            "조회 범위 내 규칙 없음", List.of(new InteractionResult.Source("식약처", "출처 URL")), LocalDate.of(2026,12,22));
    private final InteractionAnswer answer = new InteractionAnswer(List.of(first, second), result);

    @Test
    void comparesBothLabelsWithoutPromotingLabelMentionsToDurRules() {
        var other = new Ingredient("M2", "성분나", java.math.BigDecimal.TEN, "mg", "1정", "url");
        var a = new Product(11, "제품가", "회사", "url", List.of(shared), List.of(
                new Excerpt(1, Field.interactions, "성분나와 함께 복용 시 주의하세요."),
                new Excerpt(2, Field.precautions, "다른성분나와 병용 시 주의"),
                new Excerpt(3, Field.interactions, "성분나와 2시간 간격으로 복용"),
                new Excerpt(4, Field.effects, "성분나와 함께 사용")));
        var b = new Product(22, "제품나", "회사", "url", List.of(other), List.of(
                new Excerpt(1, Field.precautions, "성분가 병용 시 주의"),
                new Excerpt(2, Field.precautions, "성분가 유도체 설명")));
        var subject = new InteractionAnswer(List.of(a, b), result);
        assertThat(subject.review().sharedIngredients()).isEmpty();
        assertThat(subject.review().drugs().getFirst().notices()).containsExactly("성분나와 함께 복용 시 주의하세요.");
        assertThat(subject.review().drugs().getLast().notices()).containsExactly("성분가 병용 시 주의");
        assertThat(subject.render(null)).contains("제품가", "성분나 10mg", "허가사항", "안전하다는 뜻은 아닙니다")
                .doesNotContain("병용금기 조합으로 확인", "2시간");
    }

    @Test
    void highlightsOnlyEqualCodesAndKeepsMissingEvidenceDistinct() {
        assertThat(answer.review().sharedIngredients()).containsExactly("성분가");
        assertThat(answer.review().drugs().getFirst().notices()).isEmpty();
        assertThat(answer.render(null)).startsWith("두 약의 공통 주성분").contains("함량 미확인");
        var missing = new Product(33, "제품다", "회사", "url", List.of(), List.of());
        var subject = new InteractionAnswer(List.of(first, missing), result);
        assertThat(subject.render(null)).contains("주성분 자료 미확인").doesNotContain("같은 공식 성분 코드는 없어요");
        assertThat(subject.render(new InteractionPlan(InteractionTopic.INTERVAL, List.of())))
                .contains("간격을 정할 수 없어요").doesNotContain("시간마다");
    }

    @Test
    void prioritizesQuestionKeywordsAndRejectsAnAnswerForTheWrongPosition() {
        var excerpts = new java.util.ArrayList<Excerpt>();
        for (int i = 1; i <= 12; i++) excerpts.add(new Excerpt(i, Field.effects, "기타 효능 " + i));
        excerpts.add(new Excerpt(13, Field.effects, "질문대상 효능"));
        var product = new Product(33, "품목다", "제조사", "공식 URL", List.of(shared), excerpts);
        var subject = new InteractionAnswer(List.of(product, second), result, "첫 번째 약의 질문대상은?");
        var plan = new InteractionPlan(InteractionTopic.PURPOSE, List.of(new Citation(1, 13, "질문대상 효능")));
        assertThat(subject.render(plan)).contains("질문대상 효능");
        assertThat(subject.render(new InteractionPlan(InteractionTopic.PURPOSE,
                List.of(new Citation(2, 1, "효능 원문"))))).isEqualTo(subject.render(null));
    }

    @Test
    void separatesLabelEvidenceFromDurAndRejectsFabricatedOrMisattributedText() {
        String text = answer.render(new InteractionPlan(InteractionTopic.OVERVIEW,
                List.of(new Citation(1, 1, "성분가 관련 주의 원문"))));
        assertThat(text).contains("안전하다는 뜻은 아닙니다", "품목가 허가사항", "성분가 관련 주의 원문")
                .doesNotContain("출처 URL", "복용 지시");
        for (var invalid : List.of(new Citation(1, 1, "같이 먹어도 안전합니다"),
                new Citation(2, 1, "성분가 관련 주의 원문"), new Citation(1, 2, "복용 지시"),
                new Citation(1, 3, "별개 주의 원문"), new Citation(3, 1, "효능 원문"))) {
            assertThat(answer.render(new InteractionPlan(InteractionTopic.OVERVIEW, List.of(invalid))))
                    .isEqualTo(answer.render(null)).doesNotContain(invalid.quote());
        }
    }

    @Test
    void rejectsUnsafeLabelInstructionsAndMalformedResponsesAsAWhole() {
        var quote = new Citation(1, 3, "별개 주의 원문");
        for (var plan : List.of(
                new InteractionPlan(null, List.of()),
                new InteractionPlan(InteractionTopic.PRECAUTIONS, null),
                new InteractionPlan(InteractionTopic.PRECAUTIONS, List.of(quote, quote, quote, quote)),
                new InteractionPlan(InteractionTopic.PRECAUTIONS, List.of(new Citation(1, 4, "2시간 간격으로 복용"))),
                new InteractionPlan(InteractionTopic.PRECAUTIONS, List.of(new Citation(1, 5, "투여를 중단한다"))),
                new InteractionPlan(InteractionTopic.PRECAUTIONS, List.of(quote, new Citation(1, 1, null))),
                new InteractionPlan(InteractionTopic.INTERVAL, List.of(quote)))) {
            assertThat(answer.render(plan)).isEqualTo(answer.render(null));
        }
    }

    @Test
    void fallsBackEvenWhenDosingInstructionsMatchOfficialTextExactly() {
        for (String instruction : List.of("성분가와는 2주 간격으로 복용한다", "투여량은 1 g으로 한다",
                "복용을 멈추고 의사와 상담한다", "투여량을 줄여야 한다", "복용을 끊는다",
                "1개월 간격으로 투여한다", "0.5그램을 복용한다", "1 μg을 투여한다")) {
            var product = new Product(11, "품목가", "제조사", "공식 URL", List.of(shared),
                    List.of(new Excerpt(1, Field.precautions, instruction)));
            var subject = new InteractionAnswer(List.of(product, second), result);
            var plan = new InteractionPlan(InteractionTopic.PRECAUTIONS, List.of(new Citation(1, 1, instruction)));
            assertThat(subject.render(plan)).as(instruction).isEqualTo(subject.render(null));
        }
    }

    @Test
    void answersFromOfficialCodesAndNeverGuessesUnknownAmountsOrIntervals() {
        assertThat(answer.render(new InteractionPlan(InteractionTopic.DUPLICATION, List.of())))
                .contains("공통", "성분가");
        assertThat(answer.render(new InteractionPlan(InteractionTopic.INGREDIENTS, List.of())))
                .contains("함량 미확인");
        assertThat(answer.render(new InteractionPlan(InteractionTopic.INTERVAL, List.of())))
                .contains("간격을 정할 수 없어요").doesNotContain("복용 지시");
        assertThat(answer.render(new InteractionPlan(InteractionTopic.SOURCE, List.of())))
                .contains("2026-12-22", "출처 URL");
        var missing = new InteractionAnswer(List.of(), InteractionResult.undetermined());
        assertThat(missing.render(new InteractionPlan(InteractionTopic.DUPLICATION, List.of())))
                .contains("판단할 수 없습니다", "약사").doesNotContain("성분가");
    }
}
