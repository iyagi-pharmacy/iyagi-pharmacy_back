package com.iyagi.iyagipharmacy_back.domain.consultation.service;

import com.iyagi.iyagipharmacy_back.domain.consultation.dto.ConsultationCard;
import com.iyagi.iyagipharmacy_back.domain.drug.dto.InteractionResult;
import com.iyagi.iyagipharmacy_back.domain.drug.service.InteractionService;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

@Service
class InteractionConsultation {
    record Context(List<Long> productIds, InteractionResult result, boolean followUp) {}

    private final InteractionService interactions;
    private final ObjectMapper mapper;
    private final SymptomModel model;
    private final InteractionEvidence evidence;

    InteractionConsultation(InteractionService interactions, ObjectMapper mapper, SymptomModel model,
                            InteractionEvidence evidence) {
        this.interactions = interactions;
        this.mapper = mapper;
        this.model = model;
        this.evidence = evidence;
    }

    static List<Long> idsOf(Map<String, Object> entry) {
        return entry.get("productIds") instanceof List<?> ids ? InteractionService.orderedIds(ids) : null;
    }

    // 상담 행을 잠근 상태에서 선택 순서를 고정한다. 후속 질문에는 원래 판정의 작업 ID만 저장한다.
    Context resolve(List<Long> ids, List<Map<String, Object>> history, Map<String, Object> question) {
        if (ids != null) {
            var result = interactions.check(ids);
            question.put("productIds", ids);
            question.put("interactionResult", result);
            return new Context(ids, result, false);
        }
        for (var entry : history.reversed()) {
            if (!"USER".equals(entry.get("role")) || !"INTERACTION".equals(entry.get("mode"))) continue;
            if (entry.get("interactionJobId") != null) continue;
            var selected = idsOf(entry);
            if (selected == null || entry.get("replyErrorCode") != null) break;
            var result = storedResult(entry, history);
            if (result == null) break;
            question.put("interactionJobId", entry.get("jobId"));
            return new Context(selected, result, true);
        }
        return new Context(List.of(), null, true);
    }

    private InteractionResult storedResult(Map<String, Object> question, List<Map<String, Object>> history) {
        // 비동기 답변이 아직 저장되지 않은 경우에는 접수 시점의 판정을 사용한다.
        if (question.get("interactionResult") != null) {
            return mapper.convertValue(question.get("interactionResult"), InteractionResult.class);
        }
        for (var entry : history.reversed()) {
            if (entry == question) break;
            if (!"ASSISTANT".equals(entry.get("role")) || !java.util.Objects.equals(entry.get("jobId"), question.get("jobId"))) continue;
            if (entry.get("results") instanceof List<?> cards && cards.size() == 1
                    && cards.getFirst() instanceof Map<?, ?> card && "INTERACTION".equals(card.get("type"))) {
                var evidence = mapper.convertValue(card, ConsultationCard.class);
                if (!idsOf(question).equals(evidence.productIds())) return null;
                return new InteractionResult(evidence.result(), evidence.reason(), evidence.sources().stream()
                        .map(s -> new InteractionResult.Source(s.name(), s.url())).toList(), evidence.dataAsOf());
            }
        }
        return null;
    }

    SymptomConsultation.Reply answer(String question, Context context) {
        var result = context.result();
        var reselect = SymptomConsultation.Reply.text("병용 여부를 확인할 두 의약품을 다시 선택해 주세요.");
        if (result == null) return reselect;
        // 접수 트랜잭션이 끝난 뒤 선택한 두 품목만 읽는다. DUR 판정은 저장한 시점의 값을 유지한다.
        var products = evidence.load(context.productIds());
        String pair = products.size() == 2
                ? "‘" + products.getFirst().name() + "’ 및 ‘" + products.getLast().name() + "’"
                : "선택한 두 의약품";
        String explanation = switch (result.result()) {
            case RULE_MATCHED -> pair + "에 식약처 병용금기 규칙이 적용됩니다.\n금기 근거는 다음과 같습니다.\n" + result.reason();
            case NO_RULE_FOUND -> pair + "에 대해 " + result.reason();
            case UNDETERMINED -> pair + "의 DUR 자료를 확인할 수 없어 병용 여부를 판단할 수 없습니다. 약사에게 확인해 주세요.";
        };
        String source = result.sources().isEmpty() ? "" : "\n출처: " + result.sources().getFirst().name()
                + " (" + result.dataAsOf() + " 기준) " + result.sources().getFirst().url();
        var cards = List.of(ConsultationCard.interaction(context.productIds(), result));
        if (context.followUp()) {
            // 생성된 자유 문장을 사용하지 않고, 저장된 공식 원문과 판정만 표시한다.
            switch (model.interactionTopic(question, context)) {
                case RESELECT -> { return reselect; }
                case URGENT -> { return SymptomConsultation.Reply.text("즉시 가까운 응급실이나 지역 응급서비스에 도움을 요청하세요."); }
                case SOURCE -> {
                    if (!source.isEmpty()) return new SymptomConsultation.Reply(List.of(pair + source), cards);
                }
                case EVIDENCE -> { }
            }
        }
        return new SymptomConsultation.Reply(List.of(explanation + source), cards);
    }
}
