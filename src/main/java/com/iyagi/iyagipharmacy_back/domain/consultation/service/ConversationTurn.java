package com.iyagi.iyagipharmacy_back.domain.consultation.service;

import com.fasterxml.jackson.annotation.JsonIgnore;
import java.util.List;

public record ConversationTurn(long messageId, String role, String text, List<Candidate> candidates) {
    // 모델에는 목록 순서와 품목명만 보낸다. 실제 조회 키는 서버가 저장된 카드에서 꺼낸다.
    public record Candidate(@JsonIgnore Long productId, String title) {}
}
