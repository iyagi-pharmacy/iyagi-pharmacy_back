package com.iyagi.iyagipharmacy_back.domain.drug.dto;

import java.time.LocalDate;
import java.util.List;

public record InteractionResult(Result result, String reason, List<Source> sources, LocalDate dataAsOf) {
    public enum Result { RULE_MATCHED, NO_RULE_FOUND, UNDETERMINED }
    public record Source(String name, String url) {}

    public static InteractionResult undetermined() {
        return new InteractionResult(Result.UNDETERMINED, "DUR 데이터 미확인", List.of(), null);
    }
}
