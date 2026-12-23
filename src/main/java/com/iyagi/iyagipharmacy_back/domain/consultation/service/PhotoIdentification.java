package com.iyagi.iyagipharmacy_back.domain.consultation.service;

import com.iyagi.iyagipharmacy_back.domain.consultation.dto.ConsultationCard.Clue;
import com.iyagi.iyagipharmacy_back.domain.consultation.dto.ConsultationCard.Source;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import org.springframework.stereotype.Service;

@Service
public class PhotoIdentification {
    public enum Status { CANDIDATES, UNREADABLE, NO_MATCH, TOO_MANY }
    private static final int MAX_CARDS = 3;
    public record Candidate(long productId, String name, String type, List<Clue> matchedClues,
                            List<Source> sources, String pillImageUrl) {}
    public record Result(Status status, String message, List<Candidate> cards) {}

    private final PhotoFiles files;
    private final PhotoReader reader;
    private final PhotoEvidenceRepository evidence;

    PhotoIdentification(PhotoFiles files, PhotoReader reader, PhotoEvidenceRepository evidence) {
        this.files = files;
        this.reader = reader;
        this.evidence = evidence;
    }

    public Result identify(long userId, long fileId) {
        byte[] image = files.verified(userId, fileId);
        PhotoClues clues;
        try {
            clues = reader.extract(image);
            if (clues == null || clues.imageType() == null || clues.items() == null || clues.items().stream().anyMatch(java.util.Objects::isNull)) {
                throw new IllegalStateException();
            }
        } catch (PhotoRedactor.Unreadable unclear) {
            return unreadable();
        } catch (EvidenceUnavailable | org.springframework.dao.DataAccessException unavailable) {
            throw new EvidenceUnavailable();
        } catch (RuntimeException failure) {
            // 예외에 모델 입력이나 응답 원문이 들어 있을 수 있으므로 외부로 전달하지 않는다.
            throw new AnalysisFailed();
        }
        try {
            return search(clues);
        } catch (org.springframework.dao.DataAccessException failure) {
            throw new EvidenceUnavailable();
        }
    }

    private Result search(PhotoClues clues) {
        if (clues.imageType() == PhotoClues.Kind.UNREADABLE || clues.items().isEmpty()) {
            return unreadable();
        }
        // 여러 품목의 단서를 합치거나 임의로 일부 후보만 보여주지 않는다.
        if (clues.items().size() > 5) return tooMany(clues.imageType());
        if (clues.imageType() == PhotoClues.Kind.PILL) return searchPills(clues);
        var cards = new LinkedHashMap<Long, Candidate>();
        boolean searchable = false;
        for (var item : clues.items()) {
            if (!evidence.searchable(clues.imageType(), item)) continue;
            searchable = true;
            for (var card : evidence.find(clues.imageType(), item)) {
                cards.putIfAbsent(card.productId(), card);
                if (cards.size() > 5) return tooMany(clues.imageType());
            }
        }
        if (!searchable) return unreadable();
        if (cards.isEmpty()) {
            return new Result(Status.NO_MATCH, "공식 자료와 일치하는 후보를 찾지 못했어요. " + guidance(clues.imageType()) + " 불확실하면 약사에게 확인해 주세요.", List.of());
        }
        String note = "포장에 적힌 단서로 후보를 찾았어요. 사진만으로 확정할 수 없으니 제품명과 함량을 대조해 주세요.";
        if (cards.size() > 1 && clues.items().stream().anyMatch(item -> missing(item.strength()))) {
            note += " 함량이 보이지 않는 경우 제품명 옆의 숫자와 단위까지 함께 촬영해 주세요.";
        }
        if (cards.size() > MAX_CARDS) note += " 후보가 많아 최대 3개만 표시해요.";
        return new Result(Status.CANDIDATES, note + " 불확실하면 약사에게 확인해 주세요.",
                cards.values().stream().limit(MAX_CARDS).toList());
    }

    private record Group(int position, int priority, List<Candidate> cards, boolean corrected) {}

    private Result searchPills(PhotoClues clues) {
        var items = clues.items();
        var groups = new ArrayList<Group>();
        boolean searchable = false;
        boolean ambiguous = false;
        for (int i = 0; i < items.size(); i++) {
            var item = items.get(i);
            if (!evidence.searchable(PhotoClues.Kind.PILL, item)) continue;
            searchable = true;
            if (clues.vectors().isEmpty() && items.indexOf(item) != i) continue;
            boolean marked = (item.imprintFront() != null && !item.imprintFront().isBlank())
                    || (item.imprintBack() != null && !item.imprintBack().isBlank());
            var exact = marked ? evidence.find(PhotoClues.Kind.PILL, item) : List.<Candidate>of();
            boolean corrected = Boolean.TRUE.equals(item.ocrVariant());
            String proposed = clues.visionMarks().get(i + 1);
            if (!marked && proposed != null) {
                // Vision은 문자만 제안한다. 공식 각인과 관찰한 면의 색·형태·분할선이 모두 맞아야 한다.
                var check = new PhotoClues.Item(proposed, null, item.shape(), item.colors(),
                        item.lineFront(), null, null, null, null, true);
                exact = evidence.find(PhotoClues.Kind.PILL, check);
                corrected = !exact.isEmpty();
            }
            if (!exact.isEmpty()) {
                groups.add(new Group(i + 1, corrected ? 2 : 3, exact, corrected));
            } else if (!corrected) {
                var similar = evidence.nearMark(item);
                if (similar.isEmpty()) similar = evidence.similar(item);
                if (!similar.isEmpty()) groups.add(new Group(i + 1, marked ? 2 : 1, similar, false));
            }
        }
        if (!searchable) return unreadable();
        var similarities = PillSimilarity.compare(clues.vectors(),
                groups.stream().map(g -> new PillSimilarity.Input(g.position(), g.cards())).toList());
        var ranked = new ArrayList<Group>();
        for (var group : groups) {
            var ordered = PillSimilarity.rank(group.cards(), similarities.get(group.position()));
            if (ordered.isEmpty()) ambiguous = true;
            else ranked.add(new Group(group.position(), group.priority(), ordered, group.corrected()));
        }
        groups = ranked;
        if (groups.isEmpty()) {
            if (ambiguous) return new Result(Status.TOO_MANY, "구분하기 어려워요. " + pillGuidance(items), List.of());
            return new Result(Status.NO_MATCH, "공식 자료와 일치하는 후보를 찾지 못했어요. "
                    + pillGuidance(items), List.of());
        }
        groups.sort(java.util.Comparator.comparingInt(Group::priority).reversed());
        var cards = new LinkedHashMap<Long, Candidate>();
        // 같은 우선순위에서는 한 낱알의 결과가 다른 낱알을 밀어내지 않도록 번갈아 표시한다.
        for (int priority = 3; priority >= 1; priority--) {
            for (int rank = 0; rank < MAX_CARDS && cards.size() < MAX_CARDS; rank++) {
                for (var group : groups) {
                    if (group.priority() != priority || group.cards().size() <= rank || cards.size() == MAX_CARDS) continue;
                    var card = group.cards().get(rank);
                    var matches = new ArrayList<Clue>();
                    if (items.size() > 1) matches.add(new Clue("PILL", "낱알 " + group.position()));
                    if (priority < 3) matches.add(new Clue("SIMILAR", priority == 2 ? "유사 후보" : "외형 유사 후보"));
                    boolean corrected = group.corrected();
                    for (var clue : card.matchedClues()) {
                        matches.add(corrected && "IMPRINT".equals(clue.field())
                                ? new Clue("OCR_VARIANT", "공식 각인 " + clue.value() + "과 대조 필요") : clue);
                    }
                    cards.putIfAbsent(card.productId(), new Candidate(card.productId(), card.name(), card.type(),
                            List.copyOf(matches), card.sources(), card.pillImageUrl()));
                }
            }
        }
        String note = groups.stream().anyMatch(group -> group.priority() < 3)
                ? "유사 후보는 외형이나 일부 각인이 비슷한 품목의 예시로, 최대 3개만 표시해요. 동일한 약이라는 뜻은 아니에요."
                : "사진만으로 확정할 수 없어요. 양면 각인과 포장 정보를 대조해 주세요.";
        if (items.size() == 1 && (cards.size() > 1 || groups.getFirst().priority() < 3)) {
            note += " " + pillGuidance(items);
        }
        if (items.size() == 1 && groups.getFirst().priority() == 3 && groups.getFirst().cards().size() > MAX_CARDS)
            note += " 여러 후보 중 최대 3개만 표시해요.";
        if (items.size() > 1) note += " 최대 3개만 표시해요. 일부 낱알은 결과가 없을 수 있어요.";
        return new Result(Status.CANDIDATES, note + " 사진 결과만으로 복용하지 말고 약사에게 확인해 주세요.",
                List.copyOf(cards.values()));
    }

    private static boolean missing(String value) {
        return value == null || value.isBlank();
    }

    private static String pillGuidance(List<PhotoClues.Item> items) {
        if (items.size() > 1) return "여러 알을 분리해 한 알씩 양면을 촬영해 주세요.";
        var item = items.getFirst();
        if (Boolean.TRUE.equals(item.ocrVariant()) || missing(item.imprintFront()) && missing(item.imprintBack())) {
            return "각인이 흐리거나 비슷한 문자가 있어요. 초점을 맞춰 각인을 확대 촬영해 주세요.";
        }
        if (missing(item.imprintFront()) || missing(item.imprintBack())) {
            return "한 면만 확인됐어요. 반대쪽 각인과 분할선도 보이도록 양면을 촬영해 주세요.";
        }
        return "각인과 포장에 적힌 전체 품목명, 함량을 확인해 주세요.";
    }

    private Result unreadable() {
        return new Result(Status.UNREADABLE, "각인이나 품목명을 읽기 어려워요. 개인정보를 가리고 한 품목씩 낱알의 각인이나 포장에 적힌 제품명과 함량을 선명하게 촬영해 주세요.", List.of());
    }

    private String guidance(PhotoClues.Kind kind) {
        return kind == PhotoClues.Kind.PILL ? "한 품목의 양면 각인을 다시 촬영해 주세요."
                : "개인정보를 가리고 브랜드명 뒤의 전체 품목명과 함량이 보이도록 한 품목씩 촬영해 주세요.";
    }

    private Result tooMany(PhotoClues.Kind kind) {
        return new Result(Status.TOO_MANY, "구분하기 어려워요. " + guidance(kind), List.of());
    }

    public static final class EvidenceUnavailable extends RuntimeException {}
    public static final class AnalysisFailed extends RuntimeException {}
}
