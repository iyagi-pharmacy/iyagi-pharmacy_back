package com.iyagi.iyagipharmacy_back.domain.consultation.service;

import com.iyagi.iyagipharmacy_back.domain.consultation.dto.ConsultationCard.Clue;
import com.iyagi.iyagipharmacy_back.domain.consultation.dto.ConsultationCard.Source;
import java.util.LinkedHashMap;
import java.util.List;
import org.springframework.stereotype.Service;

@Service
public class PhotoIdentification {
    public enum Status { CANDIDATES, UNREADABLE, NO_MATCH, TOO_MANY }
    public record Candidate(long productId, String name, String type, List<Clue> matchedClues, List<Source> sources) {}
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
        if (clues.items().size() > 5) return tooMany();
        var cards = new LinkedHashMap<Long, Candidate>();
        boolean searchable = false;
        for (var item : clues.items()) {
            if (!evidence.searchable(clues.imageType(), item)) continue;
            searchable = true;
            for (var card : evidence.find(clues.imageType(), item)) {
                cards.putIfAbsent(card.productId(), card);
                if (cards.size() > 5) return tooMany();
            }
        }
        if (!searchable) return unreadable();
        if (cards.isEmpty()) {
            return new Result(Status.NO_MATCH, "공식 자료와 일치하는 후보를 찾지 못했어요. 다시 촬영하거나 약사에게 확인해 주세요.", List.of());
        }
        return new Result(Status.CANDIDATES, "사진만으로 확정할 수 없어요. 아래 후보 중 일치하는 품목을 선택해 주세요. 불확실하면 약사에게 확인해 주세요.",
                List.copyOf(cards.values()));
    }

    private Result unreadable() {
        return new Result(Status.UNREADABLE, "각인이나 품목명을 읽기 어려워요. 개인정보를 가리고 한 품목씩 선명하게 촬영해 주세요.", List.of());
    }

    private Result tooMany() {
        return new Result(Status.TOO_MANY, "구분하기 어려워요. 한 품목의 양면 각인이나 포장에 적힌 품목명과 함량을 다시 촬영해 주세요.", List.of());
    }

    public static final class EvidenceUnavailable extends RuntimeException {}
    public static final class AnalysisFailed extends RuntimeException {}
}
