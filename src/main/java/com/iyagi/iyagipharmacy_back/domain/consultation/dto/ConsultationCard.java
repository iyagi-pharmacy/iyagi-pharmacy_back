package com.iyagi.iyagipharmacy_back.domain.consultation.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.iyagi.iyagipharmacy_back.domain.drug.dto.InteractionResult;
import java.time.LocalDate;
import java.util.List;

// 증상·사진 카드와 병용 판정 카드가 동일한 SSE 및 저장 형식을 사용한다.
@JsonIgnoreProperties(ignoreUnknown = true)
public record ConsultationCard(
        Long productId, String title, String description, String sourceName, String sourceUrl,
        String precautions, String directions, String adverseEffects,
        @JsonInclude(JsonInclude.Include.NON_NULL) String name,
        @JsonInclude(JsonInclude.Include.NON_NULL) String type,
        @JsonInclude(JsonInclude.Include.NON_NULL) List<Clue> matchedClues,
        @JsonInclude(JsonInclude.Include.NON_NULL) List<Source> sources,
        @JsonInclude(JsonInclude.Include.NON_NULL) List<Long> productIds,
        @JsonInclude(JsonInclude.Include.NON_NULL) InteractionResult.Result result,
        @JsonInclude(JsonInclude.Include.NON_NULL) String reason,
        LocalDate dataAsOf,
        @JsonInclude(JsonInclude.Include.NON_NULL) InteractionReview review,
        @JsonInclude(JsonInclude.Include.NON_NULL) String pillImageUrl
) {
    public record Clue(String field, String value) {}
    // DUR 판정과 각 품목의 허가 근거를 분리해 이전 상담을 열 때도 같은 비교 결과를 보여 준다.
    public record InteractionReview(List<String> sharedIngredients, List<DrugReview> drugs) {}
    public record DrugReview(long productId, String name, List<String> ingredients,
                             String sourceUrl, List<String> notices) {}
    public record Source(String name, String url) {}

    public ConsultationCard(Long productId, String title, String description, String sourceName, String sourceUrl,
                            String precautions, String directions, String adverseEffects) {
        this(productId, title, description, sourceName, sourceUrl, precautions, directions, adverseEffects,
                null, null, null, null, null, null, null, null, null, null);
    }

    public static ConsultationCard interaction(List<Long> ids, InteractionResult evidence, InteractionReview review) {
        String title = switch (evidence.result()) {
            case RULE_MATCHED -> "병용금기 규칙 확인";
            case NO_RULE_FOUND -> "조회 범위 내 병용금기 규칙 없음";
            case UNDETERMINED -> "병용 판정 불가";
        };
        var sources = evidence.sources().stream().map(s -> new Source(s.name(), s.url())).toList();
        var source = sources.isEmpty() ? null : sources.getFirst();
        return new ConsultationCard(null, title, evidence.reason(),
                source == null ? null : source.name(), source == null ? null : source.url(),
                null, null, null, null, "INTERACTION", null, sources,
                ids, evidence.result(), evidence.reason(), evidence.dataAsOf(), review, null);
    }
}
