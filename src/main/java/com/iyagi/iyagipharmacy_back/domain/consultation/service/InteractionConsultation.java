package com.iyagi.iyagipharmacy_back.domain.consultation.service;

import com.iyagi.iyagipharmacy_back.domain.consultation.dto.ConsultationCard;
import com.iyagi.iyagipharmacy_back.domain.drug.dto.InteractionResult;
import com.iyagi.iyagipharmacy_back.domain.drug.service.InteractionService;
import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import com.iyagi.iyagipharmacy_back.global.exception.ErrorCode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import static com.iyagi.iyagipharmacy_back.domain.consultation.service.PhotoSelection.number;

@Service
class InteractionConsultation {
    private static final int MAX_EXCHANGES = 5;
    private static final int MAX_TEXT = 1200;

    record Exchange(String question, String answer) {}
    record Context(List<Long> productIds, InteractionResult result, boolean followUp, List<Exchange> history) {}

    private final InteractionService interactions;
    private final ObjectMapper mapper;
    private final InteractionPlanner planner;
    private final InteractionEvidence evidence;

    InteractionConsultation(InteractionService interactions, ObjectMapper mapper, InteractionPlanner planner,
                            InteractionEvidence evidence) {
        this.interactions = interactions;
        this.mapper = mapper;
        this.planner = planner;
        this.evidence = evidence;
    }

    static List<Long> selection(List<?> ids, Long first) {
        if (ids == null && first == null) return null;
        var ordered = InteractionService.orderedIds(ids);
        if (first == null || first.equals(ordered.getFirst())) return ordered;
        if (!first.equals(ordered.getLast())) throw new BusinessException(ErrorCode.INVALID_INPUT);
        return List.of(first, ordered.getFirst());
    }

    static List<Long> idsOf(Map<String, Object> entry) {
        return entry.get("productIds") instanceof List<?> ids ? selection(ids, number(entry.get("firstProductId"))) : null;
    }

    // 상담 행을 잠근 상태에서 선택 순서를 고정한다. 후속 질문에는 원래 판정의 작업 ID만 저장한다.
    Context resolve(List<Long> ids, List<Map<String, Object>> history, Map<String, Object> question) {
        if (ids != null) {
            var result = interactions.check(ids);
            question.put("productIds", ids);
            question.put("firstProductId", ids.getFirst());
            question.put("interactionResult", result);
            return new Context(ids, result, false, List.of());
        }
        for (var entry : history.reversed()) {
            if (!"USER".equals(entry.get("role")) || !"INTERACTION".equals(entry.get("mode"))) continue;
            if (entry.get("interactionJobId") != null) continue;
            var selected = idsOf(entry);
            if (selected == null || entry.get("replyErrorCode") != null) break;
            Long root = number(entry.get("jobId"));
            if (root == null) break;
            var result = storedResult(entry, history, root, selected);
            if (result == null) break;
            question.put("interactionJobId", root);
            // 이전 판정 카드는 보존한다. 새 기준일의 판정에는 과거 설명을 인용하지 않는다.
            var current = interactions.check(selected);
            if (current.result() == InteractionResult.Result.UNDETERMINED
                    || current.dataAsOf() == null || result.dataAsOf() == null
                    || current.dataAsOf().isAfter(result.dataAsOf())) {
                return new Context(selected, current, true, exchanges(history, root, selected, current.dataAsOf()));
            }
            if (current.dataAsOf().isBefore(result.dataAsOf())) {
                return new Context(selected, InteractionResult.undetermined(), true, List.of());
            }
            return new Context(selected, result, true, exchanges(history, root, selected, result.dataAsOf()));
        }
        return new Context(List.of(), null, true, List.of());
    }

    // 같은 두 품목을 재선택해도 새 판정이다. 답변 도착 순서 대신 최초 선택 작업과 질문 순서로 묶는다.
    private List<Exchange> exchanges(List<Map<String, Object>> history, Long root, List<Long> selected, java.time.LocalDate date) {
        var answers = new HashMap<Long, String>();
        var recent = new ArrayList<Exchange>();
        for (var entry : history.reversed()) {
            if (!"INTERACTION".equals(entry.get("mode"))) continue;
            Long job = number(entry.get("jobId"));
            if (job == null) continue;
            if ("ASSISTANT".equals(entry.get("role"))) {
                // 다른 조합의 늦은 답변과 재선택·응급 안내는 공식 판정의 맥락에 포함하지 않는다.
                var card = cardFor(entry, selected);
                if (card != null && card.get("dataAsOf") != null && !String.valueOf(date).equals(card.get("dataAsOf").toString())) continue;
                if (card != null && entry.get("text") instanceof String text) {
                    answers.put(job, text);
                }
                continue;
            }
            if (!"USER".equals(entry.get("role"))) continue;
            boolean initial = root.equals(job);
            if (!initial && !root.equals(number(entry.get("interactionJobId")))) continue;
            String answer = answers.get(job);
            if (answer != null && entry.get("replyErrorCode") == null && entry.get("text") instanceof String text) {
                recent.add(new Exchange(limit(text), limit(answer)));
            }
            if (initial || recent.size() == MAX_EXCHANGES) break;
        }
        return List.copyOf(recent.reversed());
    }

    private static String limit(String text) {
        return text.length() <= MAX_TEXT ? text : text.substring(0, MAX_TEXT - 1) + "…";
    }

    private static Map<?, ?> cardFor(Map<String, Object> entry, List<Long> selected) {
        if (entry.get("results") instanceof List<?> cards && cards.size() == 1
                && cards.getFirst() instanceof Map<?, ?> card && "INTERACTION".equals(card.get("type"))
                && card.get("productIds") instanceof List<?> ids && ids.size() == 2
                && selected.getFirst().equals(number(ids.getFirst()))
                && selected.getLast().equals(number(ids.getLast()))) {
            return card;
        }
        return null;
    }

    private InteractionResult storedResult(Map<String, Object> question, List<Map<String, Object>> history,
                                           Long root, List<Long> selected) {
        for (var entry : history.reversed()) {
            if (entry == question) break;
            if (!"ASSISTANT".equals(entry.get("role")) || !root.equals(number(entry.get("jobId")))) continue;
            var card = cardFor(entry, selected);
            if (card == null) return null;
            var saved = mapper.convertValue(card, ConsultationCard.class);
            return new InteractionResult(saved.result(), saved.reason(), saved.sources().stream()
                    .map(s -> new InteractionResult.Source(s.name(), s.url())).toList(), saved.dataAsOf());
        }
        // 최초 답변이 대기 중일 때만 임시 판정을 사용한다. 카드 없는 재선택 안내는 판정으로 복원하지 않는다.
        return mapper.convertValue(question.get("interactionResult"), InteractionResult.class);
    }

    SymptomConsultation.Reply answer(String question, Context context) {
        var result = context.result();
        var reselect = SymptomConsultation.Reply.text("병용 여부를 확인할 두 의약품을 다시 선택해 주세요.");
        if (result == null) return reselect;
        // 접수 트랜잭션이 끝난 뒤 선택한 두 품목만 읽는다. DUR 판정은 저장한 시점의 값을 유지한다.
        var products = evidence.load(context.productIds());
        var answer = new InteractionAnswer(products, result, question);
        var plan = planner.plan(question, answer.input(context.followUp(), context.history()));
        // 특수 응답으로 전환하기 전에도 형식을 검증해 잘못된 모델 출력이 카드를 누락시키지 않게 한다.
        if (plan != null && !plan.validStructure()) plan = null;
        if (plan != null && plan.topic() == SymptomModel.InteractionTopic.RESELECT) return reselect;
        if (plan != null && plan.topic() == SymptomModel.InteractionTopic.URGENT) {
            return SymptomConsultation.Reply.text("즉시 가까운 응급실이나 지역 응급서비스에 도움을 요청하세요.");
        }
        var card = ConsultationCard.interaction(context.productIds(), result, answer.review());
        String text = answer.render(plan);
        if (!context.followUp() && result.result() != InteractionResult.Result.NO_RULE_FOUND) {
            String duplication = answer.duplication();
            if (!text.contains(duplication)) text += "\n\n" + duplication;
        }
        return new SymptomConsultation.Reply(List.of(text), List.of(card));
    }
}
