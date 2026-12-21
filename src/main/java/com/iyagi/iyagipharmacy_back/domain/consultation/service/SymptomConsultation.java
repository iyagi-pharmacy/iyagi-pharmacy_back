package com.iyagi.iyagipharmacy_back.domain.consultation.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Service;

@Service
public class SymptomConsultation {
    private static final String NO_EVIDENCE = "입력한 증상에 맞는 공식 효능 근거를 충분히 찾지 못했어요. 약사와 상담해 주세요.";
    public record Reply(List<String> chunks, List<SymptomEvidenceRepository.Card> cards) {
        public static Reply text(String text) {
            return new Reply(List.of(text), List.of());
        }
    }

    private final SymptomModel model;
    private final SymptomEvidenceRepository repository;

    SymptomConsultation(SymptomModel model, SymptomEvidenceRepository repository) {
        this.model = model;
        this.repository = repository;
    }

    public Reply answer(String question) {
        var plan = model.plan(question);
        return switch (plan.route()) {
            case URGENT -> Reply.text("응급 평가가 필요할 수 있어요. 즉시 가까운 응급실이나 지역 응급서비스에 도움을 요청하세요.");
            case CLARIFY -> Reply.text("가장 불편한 증상은 무엇인가요? 언제 시작됐고 어느 정도로 불편한지 알려주세요.");
            case SEARCH -> search(question, plan.terms());
        };
    }

    private Reply search(String question, List<String> terms) {
        String query = String.join(" ", terms.stream().filter(Objects::nonNull).map(String::strip)
                .filter(term -> !term.isEmpty() && term.length() <= 40).distinct().limit(6).toList());
        if (query.isEmpty()) {
            return Reply.text(NO_EVIDENCE);
        }
        var candidates = repository.findCandidates(query);
        if (candidates.isEmpty()) {
            return Reply.text(NO_EVIDENCE);
        }
        var passages = new ArrayList<SymptomModel.Passage>();
        for (var card : candidates) {
            String text = card.description();
            passages.add(new SymptomModel.Passage(passages.size() + 1, text.substring(0, Math.min(text.length(), 1400))));
        }

        var cards = new ArrayList<SymptomEvidenceRepository.Card>();
        var chunks = new ArrayList<String>();
        for (var match : model.select(question, passages).matches()) {
            if (match == null || match.number() < 1 || match.number() > candidates.size()) {
                continue;
            }
            int idx = match.number() - 1;
            var card = candidates.get(idx);
            // 모델이 만든 문구나 검색 밖의 품목은 답변과 카드 양쪽에서 함께 제외한다.
            if (cards.contains(card) || match.quote() == null || match.quote().isBlank()
                    || !passages.get(idx).indications().contains(match.quote())) {
                continue;
            }
            cards.add(card);
            // 인용 일부만 잘라 부정이나 적용 조건이 사라지지 않도록 실제 안내는 공식 전문을 사용한다.
            String effects = card.description().length() <= 1400 ? card.description() : "공식 효능 전문은 품목 카드에서 확인해 주세요.";
            chunks.add("\n" + cards.size() + ". " + card.title() + " — " + effects);
            if (cards.size() == 5) {
                break;
            }
        }
        if (cards.isEmpty()) {
            return Reply.text(NO_EVIDENCE);
        }
        chunks.add(0, "식약처 공식 효능에서 증상과 관련된 일반의약품 후보를 찾았어요.");
        return new Reply(chunks, cards);
    }
}
