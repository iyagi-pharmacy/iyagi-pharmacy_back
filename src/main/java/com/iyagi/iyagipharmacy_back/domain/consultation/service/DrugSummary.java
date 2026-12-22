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
        source = doc;
        var lines = new ArrayList<String>();
        String heading = "";
        boolean include = !embedded;
        for (String row : clean(doc.content()).split("\\R")) {
            String line = row.strip();
            if (line.isBlank()) continue;
            var section = SECTION.matcher(line);
            if (section.matches() && line.length() < 90 && !line.endsWith(".")) {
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
            String passage = heading.isEmpty() ? line : heading + " — " + line;
            if (!line.isBlank() && passage.length() <= 320 && !line.contains("[표") && !line.startsWith("* NOS")) lines.add(passage);
        }
        sections.put(field, lines);
    }

    List<SymptomModel.Excerpt> excerpts() {
        var choices = new ArrayList<SymptomModel.Excerpt>();
        sections.forEach((field, lines) -> lines.stream().limit(120).forEach(line ->
                choices.add(new SymptomModel.Excerpt(choices.size() + 1, field, line))));
        return List.copyOf(choices);
    }

    String render(String name, String question, SymptomModel model, boolean overview) {
        if (source == null) return name + "\n해당 품목에서 요청하신 항목의 공식 자료를 찾지 못했어요.";
        var choices = excerpts();
        List<Integer> picks = List.of();
        boolean fallback = choices.size() <= 1;
        if (!fallback) {
            try {
                picks = List.copyOf(model.summarize(question, choices).numbers());
            } catch (RuntimeException ignored) {
                fallback = true;
                // 모델 장애나 잘못된 구조의 응답에도 아래에서 길이를 제한한 원문 발췌를 제공한다.
            }
        }
        var text = new StringBuilder(name);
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
            int budget = overview ? 105 : 380;
            var selected = new ArrayList<String>();
            for (Integer number : picks) {
                if (number < 1 || number > choices.size()) continue;
                var item = choices.get(number - 1);
                if (item.field() != field || selected.contains(item.text()) || item.text().length() > budget) continue;
                selected.add(item.text());
                budget -= item.text().length();
                if (selected.size() == (overview ? 2 : 4)) break;
            }
            if (selected.isEmpty() && fallback) {
                var lines = sections.getOrDefault(field, List.of());
                if (!lines.isEmpty() && lines.getFirst().length() <= budget) selected.add(lines.getFirst());
            }
            text.append(selected.isEmpty() ? "공식 원문을 확인해 주세요." : String.join("\n", selected));
        }
        return text.append("\n\n공식 자료의 일부를 발췌했어요. 전체 조건은 원문을 확인해 주세요.")
                .append("\n출처: ").append(source.sourceName()).append(" ").append(source.sourceUrl()).toString();
    }
}
