package com.iyagi.iyagipharmacy_back.domain.consultation.service;

import com.iyagi.iyagipharmacy_back.domain.consultation.dto.ConsultationCard;
import com.iyagi.iyagipharmacy_back.domain.drug.dto.InteractionResult;
import com.iyagi.iyagipharmacy_back.domain.drug.service.InteractionService;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

@Service
class InteractionConsultation {
    private static final Logger log = LoggerFactory.getLogger(InteractionConsultation.class);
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
        var answer = new InteractionAnswer(products, result);
        SymptomModel.InteractionPlan plan = null;
        try {
            plan = model.interactionPlan(question, answer.input(context.followUp()));
        } catch (RuntimeException failure) {
            // 모델 장애는 이미 완료된 서버 판정을 무효화하지 않는다. 질문과 원본 응답은 기록하지 않는다.
            log.warn("병용 답변 구성 실패 ({})", failure.getClass().getSimpleName());
        }
        if (plan != null && plan.topic() == SymptomModel.InteractionTopic.RESELECT) return reselect;
        if (plan != null && plan.topic() == SymptomModel.InteractionTopic.URGENT) {
            return SymptomConsultation.Reply.text("즉시 가까운 응급실이나 지역 응급서비스에 도움을 요청하세요.");
        }
        var card = ConsultationCard.interaction(context.productIds(), result);
        return new SymptomConsultation.Reply(List.of(answer.render(plan)), List.of(card));
    }
}
