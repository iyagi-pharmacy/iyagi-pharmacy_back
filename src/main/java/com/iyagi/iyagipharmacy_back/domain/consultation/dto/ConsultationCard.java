package com.iyagi.iyagipharmacy_back.domain.consultation.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

// 기존 증상 카드와 같은 필드를 유지하고 사진 식별 결과에만 추가 정보를 담는다.
@JsonIgnoreProperties(ignoreUnknown = true)
public record ConsultationCard(
        Long productId, String title, String description, String sourceName, String sourceUrl,
        String precautions, String directions, String adverseEffects,
        @JsonInclude(JsonInclude.Include.NON_NULL) String name,
        @JsonInclude(JsonInclude.Include.NON_NULL) String type,
        @JsonInclude(JsonInclude.Include.NON_NULL) List<Clue> matchedClues,
        @JsonInclude(JsonInclude.Include.NON_NULL) List<Source> sources
) {
    public record Clue(String field, String value) {}
    public record Source(String name, String url) {}

    public ConsultationCard(Long productId, String title, String description, String sourceName, String sourceUrl,
                            String precautions, String directions, String adverseEffects) {
        this(productId, title, description, sourceName, sourceUrl, precautions, directions, adverseEffects,
                null, null, null, null);
    }
}
