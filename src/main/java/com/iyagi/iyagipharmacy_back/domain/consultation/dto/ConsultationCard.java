package com.iyagi.iyagipharmacy_back.domain.consultation.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

// SSE와 저장 이력이 같은 카드 형식을 쓴다. 예전 카드에는 품목 ID가 없을 수 있다.
@JsonIgnoreProperties(ignoreUnknown = true)
public record ConsultationCard(Long productId, String title, String description, String sourceName,
                               String sourceUrl, String precautions, String directions, String adverseEffects) {}
