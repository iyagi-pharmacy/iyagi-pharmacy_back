package com.iyagi.iyagipharmacy_back.domain.consultation.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.web.util.HtmlUtils;

import com.iyagi.iyagipharmacy_back.domain.consultation.service.SymptomModel.Field;

// 표의 셀은 열 제목 없이 인용하면 의미가 달라지므로 상담 발췌에서는 표 전체를 제외한다.
final class DrugSummary {
    private static final Pattern TABLE = Pattern.compile(
            "(?is)<(table|tbody|thead|tfoot|tr|script|style)\\b[^>]*>.*?(?:</\\1\\s*>|\\z)");
    private static final Pattern SECTION = Pattern.compile("^(?:제\\s*)?\\d+\\.\\s*([^\\d].*)$");
    private static final Pattern TITLE = Pattern.compile(
            "효능효과|용법용량|사용상의주의사항|사용상주의사항|주의사항|이상반응|부작용|상호작용");
    private static final int OVERVIEW_LIMIT = 480;
    private static final Pattern SPECIAL_CASE = Pattern.compile(
            "증량|과량|투여량을 늘|예외|초과 투여");
    private final Map<Field, List<String>> sections = new LinkedHashMap<>();
    private SymptomEvidenceRepository.Document source;

    static String clean(String raw) {
        String decoded = HtmlUtils.htmlUnescape(raw.replace("&amp;lt;", "&lt;").replace("&amp;gt;", "&gt;"));
        return TABLE.matcher(decoded).replaceAll("\n")
                .replaceAll("(?i)</?(?:p|br|div|li|h[1-6])\\b[^>]*>", "\n")
                .replaceAll("</?[a-zA-Z][a-zA-Z0-9:-]*(?:\\s+[^>]*)?/?>", "")
                .replaceAll("\\h+", " ").strip();
    }

    void add(Field field, SymptomEvidenceRepository.Document doc, boolean embedded) {
        add(field, doc, embedded, false);
    }

    void add(Field field, SymptomEvidenceRepository.Document doc, boolean embedded, boolean overview) {
        source = doc;
        var lines = new ArrayList<String>();
        String heading = "";
        boolean include = !embedded;
        for (String row : clean(doc.content()).split("\\R")) {
            String line = row.strip();
            if (line.isBlank()) continue;
            var section = SECTION.matcher(line);
            if (section.matches() && line.length() < 90 && !line.endsWith(".")
                    && !(overview && (field == Field.effects || field == Field.directions))) {
                heading = section.group(1).strip();
                boolean adverse = heading.matches(".*(이상반응|부작용|이상사례).*");
                include = switch (field) {
                    case adverseEffects -> !embedded || adverse;
                    case interactions -> !embedded || heading.contains("상호작용");
                    case precautions -> !adverse && !heading.contains("상호작용");
                    default -> true;
                };
                continue;
            }
            if (!include || TITLE.matcher(line.replaceAll("[ ·ㆍ:]", "")).matches()) continue;
            // 목록 항목이 '투여하지 말 것' 등 상위 조건과 분리되지 않게 한다.
            if (line.matches("^\\d+\\)\\s*.*")) line = line.substring(line.indexOf(')') + 1).strip();
            if (line.isBlank() || line.contains("[표") || line.startsWith("* NOS")) continue;
            String prefix = heading.isEmpty() ? "" : heading + " — ";
            if (overview) {
                addOverview(lines, field, prefix, line);
            } else if (prefix.length() + line.length() <= 320) {
                lines.add(prefix + line);
            }
        }
        sections.put(field, lines);
    }

    // 용량과 예외 조건을 임의로 잘라내지 않는다. 긴 설명은 독립된 문장 단위로만 발췌한다.
    private static void addOverview(List<String> lines, Field field, String prefix, String line) {
        String passage = prefix + line;
        if (field == Field.directions && SPECIAL_CASE.matcher(passage).find()) return;
        if (passage.matches(".*(임상\\s*시험|통계|동물실험).*")) return;
        if (passage.length() <= 180 || field == Field.directions) {
            if (passage.length() <= OVERVIEW_LIMIT) lines.add(passage);
            return;
        }
        StringBuilder group = new StringBuilder();
        for (String sentence : line.split("(?<=[다요][.!?])\\s+")) {
            if (!group.isEmpty() && !sentence.matches("^(다만|단[, ]|그러나|이때|이 경우|또한|단독으로는|단서).*")) {
                if (prefix.length() + group.length() <= OVERVIEW_LIMIT) lines.add(prefix + group);
                group.setLength(0);
            }
            if (!group.isEmpty()) group.append(' ');
            group.append(sentence);
        }
        if (!group.isEmpty() && prefix.length() + group.length() <= OVERVIEW_LIMIT) lines.add(prefix + group);
    }

    List<SymptomModel.Excerpt> excerpts() {
        var choices = new ArrayList<SymptomModel.Excerpt>();
        sections.forEach((field, lines) -> lines.stream().limit(120).forEach(line ->
                choices.add(new SymptomModel.Excerpt(choices.size() + 1, field, line))));
        return List.copyOf(choices);
    }

    static String effectPreview(SymptomEvidenceRepository.Document doc) {
        var summary = new DrugSummary();
        summary.add(Field.effects, doc, false, true);
        return summary.sections.get(Field.effects).stream().findFirst()
                .orElse("효능을 짧게 정리하기 어려워요. 품목을 선택해 자세히 확인해 주세요.");
    }

    enum Concern {
        ALCOHOL("음주", "음주|알코올|알콜|술을|술과|술한잔|술마|맥주|소주|와인", "음주|알코올|알콜|술을|술과|술은|술이"),
        DRIVING("운전", "운전|차몰", "운전|기계조작"),
        DROWSINESS("졸음", "졸리|졸려|졸릴|졸림|졸음|잠와|잠이와|잠오", "졸리|졸려|졸릴|졸림|졸음|기면|졸린");

        final String label;
        final Pattern question;
        final Pattern evidence;

        Concern(String label, String question, String evidence) {
            this.label = label;
            this.question = Pattern.compile(question);
            this.evidence = Pattern.compile(evidence);
        }

        static Concern from(String question) {
            String compact = question.replaceAll("\\s+", "");
            for (var concern : values()) {
                if (concern.question.matcher(compact).find()) return concern;
            }
            return null;
        }
    }

    String render(String name, String question, SymptomModel model, boolean overview) {
        var concern = overview ? null : Concern.from(question);
        if (concern != null) {
            var matches = excerpts().stream().map(SymptomModel.Excerpt::text)
                    .filter(line -> concern.evidence.matcher(line.replaceAll("\\s+", "")).find())
                    .distinct().limit(3).toList();
            if (matches.isEmpty()) return name + " 설명에서 " + concern.label
                    + " 관련 내용을 확인하지 못했어요. 괜찮다고 단정할 수 없으니 약사에게 확인해 주세요.";
            return name + " 설명에 " + concern.label + " 관련 내용이 있어요.\n"
                    + String.join("\n", matches) + "\n출처: " + source.sourceName() + " " + source.sourceUrl();
        }
        if (source == null) return name + "\n해당 품목에서 요청하신 항목의 공식 자료를 찾지 못했어요.";
        var choices = excerpts();
        List<Integer> picks = List.of();
        boolean fallback = choices.size() <= 1
                || (overview && sections.values().stream().allMatch(lines -> lines.size() <= 1));
        if (!fallback) {
            try {
                picks = List.copyOf(model.summarize(question, choices).numbers());
            } catch (RuntimeException ignored) {
                fallback = true;
                // 모델 장애나 잘못된 구조의 응답에도 아래에서 길이를 제한한 원문 발췌를 제공한다.
            }
        }
        var text = new StringBuilder(name);
        if (overview) text.append("의 쓰임새와 복용 전에 살펴볼 점을 정리했어요.");
        var fields = overview ? List.of(Field.effects, Field.directions, Field.adverseEffects, Field.precautions)
                : List.copyOf(sections.keySet());
        for (Field field : fields) {
            String label = switch (field) {
                case effects -> "효능·효과";
                case directions -> "용법·용량";
                case adverseEffects -> "주요 부작용";
                case precautions -> "주의사항";
                case interactions -> "상호작용";
            };
            text.append("\n\n").append(label).append("\n");
            int budget = overview ? OVERVIEW_LIMIT : 380;
            var selected = new ArrayList<String>();
            for (Integer number : picks) {
                if (number < 1 || number > choices.size()) continue;
                var item = choices.get(number - 1);
                if (item.field() != field || selected.contains(item.text()) || item.text().length() > budget) continue;
                selected.add(item.text());
                budget -= item.text().length();
                if (selected.size() == (overview ? 2 : 4)) break;
                if (overview && OVERVIEW_LIMIT - budget >= 140) break;
            }
            if (selected.isEmpty() && (overview || fallback)) {
                var lines = sections.getOrDefault(field, List.of());
                if (!lines.isEmpty() && lines.getFirst().length() <= budget) selected.add(lines.getFirst());
            }
            if (!selected.isEmpty()) {
                text.append(String.join("\n", selected));
            } else if (!sections.containsKey(field)) {
                text.append("해당 항목의 공식 자료가 제공되지 않았어요.");
            } else if (field == Field.directions) {
                text.append("복용량과 횟수를 함께 확인할 수 없어요. 복용 전 약사에게 확인해 주세요.");
            } else {
                text.append("이 질문에 답할 만한 설명을 찾지 못했어요. 어떤 상황에서 쓰려는지 알려주시겠어요?");
            }
        }
        return text.append("\n\n약 설명에서 관련 부분을 뽑았어요.")
                .append("\n출처: ").append(source.sourceName()).append(" ").append(source.sourceUrl()).toString();
    }
}
