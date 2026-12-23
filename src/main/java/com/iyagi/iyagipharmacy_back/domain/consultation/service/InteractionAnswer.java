package com.iyagi.iyagipharmacy_back.domain.consultation.service;

import com.iyagi.iyagipharmacy_back.domain.consultation.dto.ConsultationCard.DrugReview;
import com.iyagi.iyagipharmacy_back.domain.consultation.dto.ConsultationCard.InteractionReview;
import com.iyagi.iyagipharmacy_back.domain.consultation.service.InteractionEvidence.Ingredient;
import com.iyagi.iyagipharmacy_back.domain.consultation.service.InteractionEvidence.Product;
import com.iyagi.iyagipharmacy_back.domain.consultation.service.SymptomModel.Excerpt;
import com.iyagi.iyagipharmacy_back.domain.consultation.service.SymptomModel.Field;
import com.iyagi.iyagipharmacy_back.domain.consultation.service.SymptomModel.InteractionPlan;
import com.iyagi.iyagipharmacy_back.domain.consultation.service.SymptomModel.InteractionTopic;
import com.iyagi.iyagipharmacy_back.domain.consultation.service.SymptomModel.Medicine;
import com.iyagi.iyagipharmacy_back.domain.drug.dto.InteractionResult;
import com.iyagi.iyagipharmacy_back.domain.drug.dto.InteractionResult.Result;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.stream.Collectors;

/** 모델은 답변 주제와 문단을 고르고, 판정·수치·인용문은 서버의 공식 자료에서만 구성한다. */
final class InteractionAnswer {
    // 허가 문단 안의 용량·간격이나 약 변경 지시가 개별 복약 지시처럼 전달되는 것을 방지한다.
    private static final Pattern DOSING = Pattern.compile(
            "(?iu)\\d+(?:[.,]\\d+)?\\h*(?:초|분|시간|일|주|개월|달|년|회|정|캡슐|포|방울"
                    + "|(?:밀리|마이크로|나노|킬로)?그램|(?:밀리|마이크로)?리터|[㎎㎍㎖]|(?:mcg|[μµmnk]?g|[μµm]?l|iu)(?![a-z]))"
                    + "|(?:복용|투여|처방|용량|복약|약물|약을|먹는 양).{0,20}"
                    + "(?:중단|중지|증량|감량|변경|멈추|멈춰|끊|그만|줄이|줄여|낮추|낮춰|늘리|늘려|감소시키|조절)");
    private final List<Product> products;
    private final List<Medicine> medicines;
    private final InteractionResult result;
    private final String pair;
    private final int requestedMedicine;
    private final InteractionReview review;

    InteractionAnswer(List<Product> products, InteractionResult result) {
        this(products, result, "");
    }

    InteractionAnswer(List<Product> products, InteractionResult result, String question) {
        String compactQuestion = compact(question);
        boolean first = compactQuestion.matches(".*(첫번째|첫째약|첫약|1번약|앞의약).*");
        boolean second = compactQuestion.matches(".*(두번째|둘째약|2번약|뒤의약).*");
        requestedMedicine = first == second ? 0 : first ? 1 : 2;
        this.products = products;
        this.result = result;
        this.pair = products.size() == 2
                ? "‘" + products.getFirst().name() + "’ 및 ‘" + products.getLast().name() + "’"
                : "선택한 두 의약품";
        var keywords = Pattern.compile("[가-힣a-zA-Z0-9]{2,}").matcher(question).results()
                .map(m -> m.group().replaceFirst("(은|는|이|가|을|를|에|도|과|와)$", ""))
                .filter(word -> word.length() >= 2).distinct().limit(12).toList();
        var inputs = new ArrayList<Medicine>();
        var reviews = new ArrayList<DrugReview>();
        var shared = new LinkedHashSet<String>();
        for (int i = 0; i < products.size(); i++) {
            var product = products.get(i);
            var other = products.get(1 - i);
            var passages = new ArrayList<Excerpt>();
            var names = other.ingredients().stream().filter(item -> item.code() != null && !item.code().isBlank())
                    .filter(item -> product.ingredients().stream().noneMatch(own -> item.code().equals(own.code())))
                    .map(Ingredient::name).toList();
            var crossReferences = referencePattern(other.name(), names);
            var allReferences = referencePattern(other.name(), other.ingredients().stream().map(Ingredient::name).toList());
            if (i == 0) {
                for (var item : product.ingredients()) {
                    if (item.code() != null && !item.code().isBlank()
                            && other.ingredients().stream().anyMatch(b -> item.code().equals(b.code()))) {
                        shared.add(item.name());
                    }
                }
            }
            // 성분이 양쪽에 있으면 자기 약의 설명일 수 있으므로 교차 근거로 중복 집계하지 않는다.
            var notices = product.excerpts().stream()
                    .filter(e -> e.field() == Field.interactions || e.field() == Field.precautions)
                    .filter(e -> e.field() == Field.interactions || COMBINATION.matcher(e.text()).find())
                    .map(Excerpt::text).filter(text -> !DOSING.matcher(text).find())
                    .filter(text -> crossReferences.matcher(text).find())
                    .distinct().limit(2).toList();
            var ingredients = product.ingredients().stream().map(InteractionAnswer::ingredient).toList();
            reviews.add(new DrugReview(product.productId(), product.name(), ingredients, product.sourceUrl(), notices));
            // 긴 허가문서가 다른 품목의 근거를 밀어내지 않게 항목별로 제한한다.
            for (var field : List.of(Field.interactions, Field.precautions, Field.adverseEffects, Field.effects)) {
                var relevance = new java.util.HashMap<Integer, Integer>();
                product.excerpts().stream().filter(e -> e.field() == field)
                        .filter(e -> !DOSING.matcher(e.text()).find())
                        .sorted(java.util.Comparator.comparingInt((Excerpt e) -> relevance.computeIfAbsent(e.number(),
                                ignored -> (allReferences.matcher(e.text()).find() ? 20 : 0)
                                        + (int) keywords.stream().filter(e.text()::contains).count())).reversed())
                        .limit(8).forEach(passages::add);
            }
            inputs.add(new Medicine(product.name(), product.manufacturer(), product.sourceUrl(),
                    ingredients, passages));
        }
        this.medicines = List.copyOf(inputs);
        this.review = new InteractionReview(List.copyOf(shared), List.copyOf(reviews));
    }

    SymptomModel.InteractionEvidenceInput input(boolean followUp, List<InteractionConsultation.Exchange> history) {
        return new SymptomModel.InteractionEvidenceInput(medicines, result, followUp, history);
    }

    InteractionReview review() {
        if (result.result() == Result.RULE_MATCHED && review.sharedIngredients().isEmpty()
                && review.drugs().stream().allMatch(drug -> drug.notices().isEmpty())) return null;
        return review;
    }

    private static final Pattern COMBINATION = Pattern.compile("병용|함께|같이|동시|상호작용|투여 중|복용 중");

    // '리튬'을 '탄산리튬'으로, '아스피린'을 다른 복합 명칭으로 임의 확장하지 않는다.
    private static Pattern referencePattern(String product, List<String> ingredients) {
        String alternatives = Stream.concat(Stream.of(product), ingredients.stream())
                .filter(name -> name != null && name.strip().length() >= 2)
                .map(name -> name.strip().replaceAll("\\h+", " ")).distinct()
                .map(name -> Pattern.quote(name).replace(" ", "\\E\\h*\\Q"))
                .collect(Collectors.joining("|"));
        if (alternatives.isEmpty()) return Pattern.compile("(?!)");
        return Pattern.compile("(?iu)(?<![가-힣a-z0-9])(?:" + alternatives + ")"
                + "(?=(?:과|와|을|를|이|가|은|는|의|에|도|으로|로)?(?:$|[^가-힣a-z0-9]))");
    }

    private static boolean mentions(String text, Product other) {
        return referencePattern(other.name(), other.ingredients().stream().map(Ingredient::name).toList())
                .matcher(text).find();
    }

    private static String compact(String value) {
        return value.replaceAll("\\s+", "").toLowerCase(java.util.Locale.ROOT);
    }

    private static String ingredient(Ingredient item) {
        if (item.amount() == null || item.basis() == null || item.unit() == null) return item.name() + " (함량 미확인)";
        return item.name() + " " + item.amount().stripTrailingZeros().toPlainString() + item.unit()
                + " (" + item.basis() + " 기준)";
    }

    String render(InteractionPlan plan) {
        String verdict = switch (result.result()) {
            case RULE_MATCHED -> "두 약은 함께 쓰면 안 돼요. 식약처 DUR에서 병용금기로 확인된 조합이에요.\n" + pair;
            case NO_RULE_FOUND -> "이번 조회 결과가 함께 복용해도 안전하다는 뜻은 아닙니다.";
            case UNDETERMINED -> result.dataAsOf() != null && !result.sources().isEmpty()
                    ? pair + "\n" + result.reason()
                    : pair + "의 DUR 자료가 부족해 병용 여부를 판단할 수 없습니다. 두 약의 포장이나 처방전을 약사에게 보여 주세요.";
        };
        if (result.result() == Result.NO_RULE_FOUND) {
            return noRuleAnswer(plan, verdict);
        }
        String fallback = verdict + (result.result() == Result.RULE_MATCHED ? "\n" + result.reason() : "");
        if (plan == null || !plan.validStructure()) {
            return fallback;
        }
        String quotes = verifiedQuotes(plan);
        if (quotes == null) return fallback;
        return switch (plan.topic()) {
            case SOURCE -> result.sources().isEmpty() ? verdict + "\n확인된 출처와 기준일이 없어요."
                    : pair + "의 판정 근거는 " + result.dataAsOf() + " 기준 "
                    + result.sources().getFirst().name() + "입니다.\n" + result.sources().getFirst().url();
            case INGREDIENTS -> ingredients() + "\n\n" + verdict;
            case DUPLICATION -> duplication() + "\n\n" + verdict;
            case CAUSE -> fallback + "\n이 판정만으로 특정 성분을 원인으로 단정할 수 없어요.\n" + ingredients();
            case INTERVAL -> verdict + "\n이 자료로는 안전한 복용 간격을 정할 수 없어요. 복용 시간을 바꾸기 전에 처방한 의료진이나 약사와 확인해 주세요.";
            case SIMPLE -> result.result() == Result.UNDETERMINED ? verdict
                    : "두 약은 함께 쓰면 안 돼요.\n" + pair + "\n"
                    + result.reason() + "\n복용 중인 약을 바꾸기 전에 처방한 의료진에게 확인해 주세요.";
            case EVIDENCE -> result.result() == Result.UNDETERMINED ? verdict
                    : verdict + "\n함께 사용할 때 우려되는 문제는 다음과 같아요.\n"
                    + result.reason() + "\n처방약을 임의로 중단하거나 변경하지 말고 처방한 의료진에게 확인해 주세요.";
            case OVERVIEW -> result.result() == Result.UNDETERMINED ? verdict
                    : verdict + "\n" + (quotes.isEmpty() ? "" : quotes + "\n")
                    + "복용 중인 약을 임의로 바꾸지 말고 처방한 의료진에게 확인해 주세요.";
            case PURPOSE, PRECAUTIONS, ADVERSE_EFFECTS -> verdict + "\n\n" + (quotes.isEmpty()
                    ? "질문에 직접 답할 수 있는 허가 문단을 확인하지 못했어요." : quotes);
            default -> fallback;
        };
    }

    private String noRuleAnswer(InteractionPlan plan, String verdict) {
        String quotes = plan != null && plan.validStructure() ? verifiedQuotes(plan) : null;
        var topic = quotes == null ? InteractionTopic.OVERVIEW : plan.topic();
        String comparison = duplication();
        if (review.sharedIngredients().isEmpty() && review.drugs().size() == 2) {
            comparison = review.drugs().stream().map(drug -> drug.name() + " · "
                    + (drug.ingredients().isEmpty() ? "주성분 자료 미확인"
                    : String.join(", ", drug.ingredients().stream().limit(3).toList())
                    + (drug.ingredients().size() > 3 ? " 외 " + (drug.ingredients().size() - 3) + "종" : "")))
                    .collect(Collectors.joining("\n")) + "\n\n" + comparison;
        }
        boolean hasNotice = review.drugs().stream().anyMatch(drug -> !drug.notices().isEmpty());
        if (hasNotice) comparison += "\n한쪽 약의 허가사항에 다른 약이나 성분이 나와요. 약사와 함께 해당 조건을 확인해 주세요.";
        String next = "같이 복용해도 된다고 말씀드리기는 어려워요. 복용 전에 약사에게 두 약을 보여 주세요.";
        if (review.sharedIngredients().isEmpty() && !hasNotice) comparison = next + "\n\n" + comparison;
        String detail = switch (topic) {
            case SIMPLE -> review.sharedIngredients().isEmpty() && !hasNotice ? next + "\n" + pair : comparison;
            case INGREDIENTS -> ingredients();
            case DUPLICATION -> duplication();
            case SOURCE -> result.sources().isEmpty() ? "DUR 출처와 기준일을 확인할 수 없어요."
                    : result.dataAsOf() + " 기준 " + result.sources().getFirst().name() + " " + result.sources().getFirst().url();
            case INTERVAL -> "공식 자료만으로 안전한 복용 간격을 정할 수 없어요. 시간을 바꾸기 전에 약사에게 확인해 주세요.";
            case PURPOSE, PRECAUTIONS, ADVERSE_EFFECTS -> quotes.isEmpty()
                    ? "질문에 직접 답할 수 있는 허가 문단을 확인하지 못했어요." : quotes;
            case CAUSE, EVIDENCE -> comparison + "\n이 결과만으로 두 약의 모든 상호작용을 확인할 수는 없어요.";
            case OVERVIEW -> quotes == null || quotes.isEmpty() ? comparison : comparison + "\n" + quotes;
            default -> comparison;
        };
        return detail + "\n\n" + verdict;
    }

    private String ingredients() {
        if (medicines.isEmpty()) return "두 제품의 주성분 자료를 확인할 수 없어요.";
        var selected = requestedMedicine == 0 ? medicines : List.of(medicines.get(requestedMedicine - 1));
        return selected.stream().map(m -> m.name() + "의 주성분\n"
                + (m.ingredients().isEmpty() ? "확인 가능한 성분 정보가 없어요." : String.join(", ", m.ingredients())))
                .collect(Collectors.joining("\n"));
    }

    String duplication() {
        if (products.size() != 2 || products.stream().anyMatch(p -> p.ingredients().isEmpty())) {
            return "두 약의 주성분 자료가 모두 있어야 중복 여부를 비교할 수 있어요.";
        }
        var first = products.getFirst();
        var second = products.getLast();
        var shared = new LinkedHashSet<String>();
        for (var item : first.ingredients()) {
            if (item.code() == null || item.code().isBlank()) continue;
            for (var other : second.ingredients()) {
                if (!item.code().equals(other.code())) continue;
                shared.add(first.name() + " · " + ingredient(item) + "\n"
                        + second.name() + " · " + ingredient(other));
            }
        }
        return shared.isEmpty() ? "확인된 주성분 중 같은 공식 성분 코드는 없어요. 유사한 작용까지 비교한 결과는 아니에요."
                : "두 약의 공통 주성분을 확인했어요.\n" + String.join("\n", shared)
                + "\n성분이 중복되므로 함께 복용하기 전에 약사에게 확인해 주세요.";
    }

    private String verifiedQuotes(InteractionPlan plan) {
        var lines = new LinkedHashSet<String>();
        for (var pick : plan.citations()) {
            if (pick.medicine() > medicines.size()) return null;
            if (requestedMedicine != 0 && plan.topic() != InteractionTopic.OVERVIEW
                    && requestedMedicine != pick.medicine()) return null;
            var medicine = medicines.get(pick.medicine() - 1);
            // 문단 번호는 품목마다 다시 시작한다. 부분 인용이나 부정 표현 삭제를 허용하지 않는다.
            var excerpt = medicine.excerpts().stream()
                    .filter(e -> e.number() == pick.number() && e.text().equals(pick.quote())).findFirst();
            if (excerpt.isEmpty() || DOSING.matcher(excerpt.get().text()).find()) return null;
            var field = excerpt.get().field();
            boolean warning = field == Field.interactions || field == Field.precautions;
            boolean valid = switch (plan.topic()) {
                case PURPOSE -> field == Field.effects;
                case ADVERSE_EFFECTS -> field == Field.adverseEffects;
                case PRECAUTIONS -> warning;
                case OVERVIEW -> warning && mentions(pick.quote(), products.get(2 - pick.medicine()));
                default -> false;
            };
            if (!valid) return null;
            lines.add(medicine.name() + " 허가사항에서 발췌\n“" + excerpt.get().text() + "”");
        }
        return String.join("\n", lines);
    }
}
