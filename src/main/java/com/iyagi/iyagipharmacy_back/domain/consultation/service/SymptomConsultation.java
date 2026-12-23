package com.iyagi.iyagipharmacy_back.domain.consultation.service;

import com.iyagi.iyagipharmacy_back.domain.consultation.dto.ConsultationCard;
import com.iyagi.iyagipharmacy_back.domain.consultation.dto.ConsultationMessageRequest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import org.springframework.stereotype.Service;

@Service
public class SymptomConsultation {
    private static final String URGENT_NOTICE = "응급 평가가 필요할 수 있어요. 즉시 가까운 응급실이나 지역 응급서비스에 도움을 요청하세요.";
    private static final String NO_EVIDENCE = "지금 말씀만으로는 맞는 약을 고르기 어려워요. 어디가 어떻게 불편한지, 언제부터 그랬는지 조금 더 알려주시겠어요?";
    public record Reply(List<String> chunks, List<ConsultationCard> cards) {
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

    public Reply answer(String question, List<ConversationTurn> history) {
        var context = history.stream().filter(turn -> !("ASSISTANT".equals(turn.role())
                && URGENT_NOTICE.equals(turn.text().strip()))).toList();
        var plan = model.plan(question, context);
        if (plan.route() != SymptomModel.Route.URGENT && repeatDose(question)) return doseQuestion();
        return switch (plan.route()) {
            case URGENT -> urgent();
            case CLARIFY -> Reply.text("가장 불편한 증상은 무엇인가요? 언제 시작됐고 어느 정도로 불편한지 알려주세요.");
            case SEARCH -> search(question, plan, context);
            case FOLLOW_UP -> followUp(question, plan.reference(), history);
        };
    }

    List<String> photoDescriptions(PhotoIdentification.Result result) {
        if (result.cards().isEmpty()) return List.of(result.message());
        var chunks = new ArrayList<String>();
        chunks.add(result.message());
        Map<Long, SymptomEvidenceRepository.Document> effects;
        try {
            effects = repository.photoEffects(result.cards().stream().map(PhotoIdentification.Candidate::productId).toList());
        } catch (org.springframework.dao.DataAccessException unavailable) {
            // 효능 조회 장애가 있어도 사진 판독 결과와 재촬영 안내는 유지한다.
            chunks.add("\n지금은 후보별 효능을 불러오지 못했어요. 잠시 후 품목을 선택해 다시 확인해 주세요.");
            return chunks;
        }
        chunks.add("\n\n후보별로 어떤 때 쓰는 약인지 살펴볼게요.");
        int index = 0;
        for (var candidate : result.cards()) {
            var doc = effects.get(candidate.productId());
            String effect = doc == null ? "이 품목의 효능 자료를 찾지 못했어요." : DrugSummary.effectPreview(doc);
            chunks.add("\n\n" + (++index) + ". " + candidate.name() + "\n" + effect);
        }
        chunks.add("\n\n포장이나 각인과 일치하는 후보를 선택하면 복용법과 주의사항도 알려드릴게요.");
        return chunks;
    }

    private boolean repeatDose(String question) {
        return question.replaceAll("\\s+", "").matches(".*(또|다시|한번더|하나더|한알더|추가로)(먹|복용|마셔|써).*");
    }

    private Reply doseQuestion() {
        return Reply.text("지금 한 번 더 복용해도 되는지는 아직 판단하기 어려워요. 약 이름과 함량, 마지막으로 먹은 시각과 양, 오늘 총복용량을 알려주세요. 추가 복용 전에는 약사에게 확인해 주세요.");
    }

    Reply answerSelected(String question, PhotoSelection.Selected selected) {
        if (ConsultationMessageRequest.PRODUCT_OVERVIEW.equals(question)) {
            return productAnswer(selected.productId(), selected.name(), question, null, true);
        }
        // 모델은 질문의 의도와 공식 문서 항목만 선택한다. 조회하는 품목은 접수 시 검증된 ID로 고정한다.
        var candidate = new ConversationTurn.Candidate(selected.productId(), selected.name());
        var turn = new ConversationTurn(selected.resultMessageId(), "ASSISTANT", "사용자가 선택한 품목", List.of(candidate));
        var plan = model.plan(question, List.of(turn));
        if (plan.route() == SymptomModel.Route.URGENT) return urgent();
        if (repeatDose(question)) return doseQuestion();
        if (plan.route() != SymptomModel.Route.FOLLOW_UP || plan.reference() == null
                || plan.reference().field() == null) {
            return Reply.text("선택한 품목의 효능, 용법, 주의사항, 부작용, 상호작용 중 어떤 정보가 궁금하신가요?");
        }
        return productAnswer(selected.productId(), selected.name(), question, plan.reference().field(), true);
    }

    private Reply productAnswer(long id, String name, String question, SymptomModel.Field requested, boolean photo) {
        var summary = new DrugSummary();
        var fields = requested == null ? List.of(SymptomModel.Field.effects, SymptomModel.Field.directions,
                SymptomModel.Field.adverseEffects, SymptomModel.Field.precautions) : List.of(requested);
        boolean focused = requested != null && DrugSummary.Concern.from(question) != null;
        if (focused) fields = List.of(SymptomModel.Field.precautions, SymptomModel.Field.adverseEffects,
                SymptomModel.Field.interactions);
        var documents = new HashMap<String, Optional<SymptomEvidenceRepository.Document>>();
        Function<String, Optional<SymptomEvidenceRepository.Document>> lookup = key ->
                documents.computeIfAbsent(key, k -> photo ? repository.findSelectedDocument(id, k)
                        : repository.findDocument(id, k));
        for (var field : fields) {
            var document = lookup.apply(field.name());
            if (document.isPresent()) {
                name = document.get().name();
                summary.add(field, document.get(), false, requested == null);
            } else if (field == SymptomModel.Field.adverseEffects || field == SymptomModel.Field.interactions) {
                // 허가 자료에는 별도 항목 없이 사용상의 주의사항 안에만 해당 절이 있는 품목도 있다.
                lookup.apply("precautions")
                        .ifPresent(doc -> summary.add(field, doc, true, requested == null));
            }
        }
        return Reply.text(summary.render(name, question, model, requested == null));
    }

    private Reply urgent() {
        return Reply.text(URGENT_NOTICE);
    }

    private Reply followUp(String question, SymptomModel.Reference ref, List<ConversationTurn> history) {
        var clarify = Reply.text("어느 후보의 어떤 정보가 궁금하신가요? 후보 번호나 품목명과 확인할 항목을 알려주세요.");
        if (ref == null || ref.messageId() == null || ref.position() == null || ref.field() == null) {
            return clarify;
        }
        for (var turn : history) {
            if (turn.messageId() != ref.messageId() || !"ASSISTANT".equals(turn.role())) {
                continue;
            }
            if (ref.position() < 1 || ref.position() > turn.candidates().size()) {
                return clarify;
            }
            Long productId = turn.candidates().get(ref.position() - 1).productId();
            if (productId == null) {
                return Reply.text("이전 카드에 품목 식별자가 없어 공식 정보를 확인하기 어려워요. 품목을 다시 검색해 주세요.");
            }
            // 카드 스냅샷은 참조 대상을 고르는 데만 사용하고, 답변은 현재 공식 문서로 구성한다.
            if (ref.compareWith() != null) {
                int other = ref.compareWith();
                if (other < 1 || other > turn.candidates().size() || other == ref.position()
                        || ref.field() != SymptomModel.Field.effects) return clarify;
                var otherId = turn.candidates().get(other - 1).productId();
                if (otherId == null || otherId.equals(productId)) return clarify;
                var a = repository.findDocument(productId, "effects");
                var b = repository.findDocument(otherId, "effects");
                if (a.isEmpty() || b.isEmpty()) return Reply.text("두 약의 효능 자료가 모두 있어야 비교할 수 있어요.");
                return Reply.text("어느 쪽이 더 나은지는 가장 불편한 증상에 따라 달라요.\n\n"
                        + comparison(a.get()) + "\n\n" + comparison(b.get())
                        + "\n\n지금 가장 줄이고 싶은 증상은 무엇인가요?");
            }
            return productAnswer(productId, turn.candidates().get(ref.position() - 1).title(), question, ref.field(), false);
        }
        return clarify;
    }

    private String comparison(SymptomEvidenceRepository.Document doc) {
        return doc.name() + "\n" + DrugSummary.effectPreview(doc) + "\n출처: " + doc.sourceName() + " " + doc.sourceUrl();
    }

    private Reply search(String question, SymptomModel.Plan plan, List<ConversationTurn> history) {
        if (plan.terms().isEmpty()) return Reply.text("지금 가장 불편한 증상을 조금 더 알려주세요.");
        var queries = new LinkedHashSet<String>();
        queries.add(String.join(" ", plan.terms()));
        queries.addAll(plan.terms());
        var pool = new LinkedHashMap<Long, ConsultationCard>();
        for (var query : queries) {
            for (var card : repository.findCandidates(query)) pool.putIfAbsent(card.productId(), card);
        }
        var candidates = ranked(new ArrayList<>(pool.values()), plan.terms());
        var reply = select(question, candidates, history, plan);
        String alternate = String.join(" ", plan.alternateTerms());
        if (!reply.cards().isEmpty()) return reply;
        if (alternate.isEmpty() || queries.contains(alternate)) return noCandidates(plan);
        var retry = ranked(repository.findCandidates(alternate), plan.alternateTerms());
        if (candidates.containsAll(retry)) return noCandidates(plan);
        var second = select(question, retry, history, plan);
        return second.cards().isEmpty() ? noCandidates(plan) : second;
    }

    private Reply noCandidates(SymptomModel.Plan plan) {
        return Reply.text(plan.safetyTerms().isEmpty() ? NO_EVIDENCE
                : "말씀하신 조건에 맞는 후보를 공식 자료에서 확인하기 어려워요. 복용 전 약사에게 확인해 주세요.");
    }

    private List<ConsultationCard> ranked(List<ConsultationCard> cards, List<String> terms) {
        // 주 증상 직접 일치를 우선하고, 같은 점수에서는 전문 검색 순서를 유지한다.
        var normalized = terms.stream().map(term -> term.replace(" ", "")).toList();
        Map<Long, Integer> scores = new LinkedHashMap<>();
        for (var card : cards) {
            String effects = card.description().replace(" ", "");
            int score = 0;
            for (int i = 0; i < terms.size(); i++) {
                if (effects.contains(normalized.get(i))) score += i == 0 ? terms.size() : 1;
            }
            scores.put(card.productId(), score);
        }
        return cards.stream().sorted(Comparator.comparingInt((ConsultationCard card) -> scores.get(card.productId()))
                .reversed()).limit(15).toList();
    }

    private Reply select(String question, List<ConsultationCard> candidates, List<ConversationTurn> history,
                         SymptomModel.Plan plan) {
        if (candidates.isEmpty()) return Reply.text(NO_EVIDENCE);
        var formulas = repository.formulas(candidates.stream().map(ConsultationCard::productId).toList());
        var passages = new ArrayList<SymptomModel.Passage>();
        for (var card : candidates) {
            String text = card.description();
            var formula = formulas.get(card.productId());
            String warnings = null;
            if (!plan.safetyTerms().isEmpty() && card.precautions() != null) {
                String cleaned = DrugSummary.clean(card.precautions());
                // 일부만 보내서 금기나 조건이 빠지면 적합성을 확인한 것으로 취급하지 않는다.
                if (!cleaned.isBlank() && cleaned.length() <= 2400) warnings = cleaned;
            }
            passages.add(new SymptomModel.Passage(passages.size() + 1, text.substring(0, Math.min(text.length(), 1400)),
                    warnings, formula == null ? null : formula.components().size()));
        }

        var cards = new ArrayList<ConsultationCard>();
        var chunks = new ArrayList<String>();
        boolean brief = question.replaceAll("\\s+", "").matches(".*(결론만|간단히|짧게|한개만|하나만|딱하나|뭐먹으라고).*");
        var matches = model.select(question, passages, history, plan).matches();
        var seen = new HashSet<SymptomEvidenceRepository.Formula>();
        for (var match : matches) {
            if (match == null || match.number() < 1 || match.number() > candidates.size()) {
                continue;
            }
            int idx = match.number() - 1;
            var card = candidates.get(idx);
            if (!plan.safetyTerms().isEmpty() && passages.get(idx).precautions() == null) continue;
            // 모델이 만든 문구나 검색 밖의 품목은 답변과 카드 양쪽에서 함께 제외한다.
            if (cards.contains(card) || match.quote() == null || match.quote().isBlank()
                    || !passages.get(idx).indications().contains(match.quote())) {
                continue;
            }
            var formula = formulas.get(card.productId());
            if (formula != null && !seen.add(formula)) continue;
            cards.add(card);
            // 짧은 효능은 조건까지 그대로 보여 주고, 긴 전문은 카드에 남긴다.
            String effects = card.description().length() <= 180 ? card.description() : "";
            var supported = plan.terms().stream()
                    .filter(term -> match.quote().replace(" ", "").contains(term.replace(" ", ""))).toList();
            String reason = supported.isEmpty() ? "" : " (효능에 명시된 증상: " + String.join(", ", supported) + ")";
            if (cards.size() == 1) {
                String focus = supported.isEmpty() ? "말씀하신 증상" : String.join("·", supported);
                chunks.add(focus + " 때문에 불편하시다면 이 약부터 살펴보세요.");
            }
            if (!brief || cards.size() == 1) {
                chunks.add("\n" + cards.size() + ". " + card.title() + reason + (effects.isEmpty() ? "" : " — " + effects));
            }
            if (cards.size() == 5) {
                break;
            }
        }
        if (cards.isEmpty()) {
            return Reply.text(NO_EVIDENCE);
        }
        if (cards.size() > 1) chunks.add("\n각각 따로 고려할 수 있는 후보예요. 임의로 함께 복용하지 마세요.");
        chunks.add("\n복용 전에는 평소 먹는 약과 성분이 겹치지 않는지, 주의할 점이 있는지 약사에게 확인해 주세요.");
        return new Reply(chunks, cards);
    }
}
