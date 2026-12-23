package com.iyagi.iyagipharmacy_back.domain.consultation.service;

import com.iyagi.iyagipharmacy_back.domain.consultation.service.PhotoIdentification.Candidate;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

final class PillSimilarity {
    private static final JsonMapper JSON = new JsonMapper();
    record Input(int position, List<Candidate> cards) {}
    private record Request(int position, String vector, List<String> keys) {}

    private static String key(Candidate card) {
        return PhotoEvidenceRepository.imageKey(card.pillImageUrl());
    }

    // 전체 사진당 한 번만 로컬 비교한다. 캐시 미스나 장애가 있어도 식별 단서를 유지한다.
    static Map<Integer, Map<String, Double>> compare(List<String> vectors, List<Input> inputs) {
        if (vectors == null || vectors.isEmpty()) return Map.of();
        var requests = inputs.stream().filter(i -> i.cards().size() > 1 && i.position() <= vectors.size())
                .map(i -> new Request(i.position(), vectors.get(i.position() - 1), i.cards().stream()
                        .map(PillSimilarity::key).filter(java.util.Objects::nonNull).distinct().toList()))
                .filter(r -> r.keys().size() > 1).toList();
        if (requests.isEmpty()) return Map.of();
        var root = Path.of("").toAbsolutePath();
        var builder = new ProcessBuilder(root.resolve(".venv-photo/bin/python").toString(), "-I", "-B",
                root.resolve("scripts/pill_vectors.py").toString());
        builder.environment().clear();
        builder.redirectError(ProcessBuilder.Redirect.DISCARD);
        try {
            var process = builder.start();
            try {
                try (var out = process.getOutputStream()) {
                    JSON.writeValue(out, requests);
                }
                if (process.waitFor(5, TimeUnit.SECONDS) && process.exitValue() == 0) {
                    return JSON.readValue(process.getInputStream().readNBytes(16384), new TypeReference<>() {});
                }
            } finally {
                if (process.isAlive()) process.destroyForcibly();
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (IOException | tools.jackson.core.JacksonException unavailable) {
            return Map.of();
        }
        return Map.of();
    }

    // 대규모 후보는 공식 이미지 전체 비교를 거친 결과만 사용한다. 색인이 없을 때 ID 순으로 추측하지 않는다.
    static List<Candidate> rank(List<Candidate> cards, Map<String, Double> similarities) {
        if (cards.size() > PhotoEvidenceRepository.SHORTLIST) {
            if (similarities == null || similarities.isEmpty()) return List.of();
            cards = cards.stream().filter(c -> key(c) != null && similarities.containsKey(key(c))).toList();
            if (cards.isEmpty()) return List.of();
        }
        boolean complete = similarities != null && cards.stream().allMatch(c ->
                key(c) != null && similarities.containsKey(key(c)) && Double.isFinite(similarities.get(key(c))));
        var scores = new HashMap<Long, Double>();
        for (var card : cards) {
            double score = card.matchedClues().stream().mapToInt(clue -> switch (clue.field()) {
                case "IMPRINT" -> 40;
                case "SHAPE" -> 12;
                case "COLOR" -> 10;
                case "LINE" -> 5;
                case "DIFFERENCE" -> -8;
                default -> 0;
            }).sum();
            if (complete) score += 30 * similarities.get(key(card));
            scores.put(card.productId(), score);
        }
        var ordered = cards.stream().sorted(Comparator.comparingDouble(
                (Candidate c) -> scores.get(c.productId())).reversed()).toList();
        // 동점인 다수의 후보를 품목 등록순만으로 확정하지 않는다.
        if (ordered.size() > 5 && ordered.getFirst().matchedClues().stream().anyMatch(c -> c.field().equals("IMPRINT"))
                && scores.get(ordered.getFirst().productId()) - scores.get(ordered.get(5).productId()) < 1) return List.of();
        return ordered.stream().limit(PhotoEvidenceRepository.SHORTLIST).toList();
    }
}
