package com.iyagi.iyagipharmacy_back.domain.consultation.service;

import com.fasterxml.jackson.annotation.JsonIgnore;
import java.util.List;
import java.util.Map;

// 한 항목에는 한 낱알 또는 한 품목 줄에서 읽은 단서만 담는다.
record PhotoClues(Kind imageType, List<Item> items, @JsonIgnore List<String> vectors,
                   @JsonIgnore Map<Integer, String> visionMarks) {
    PhotoClues {
        visionMarks = visionMarks == null ? Map.of() : Map.copyOf(visionMarks);
        vectors = vectors == null ? List.of() : List.copyOf(vectors);
    }

    PhotoClues(Kind imageType, List<Item> items) {
        this(imageType, items, List.of(), Map.of());
    }

    enum Kind { PILL, PACKAGE, PRESCRIPTION, UNREADABLE }

    record Item(String imprintFront, String imprintBack, String shape, List<String> colors,
                String lineFront, String lineBack, String productName, String strength, String manufacturer,
                Boolean ocrVariant) {
        Item(String front, String back, String shape, List<String> colors, String lineFront, String lineBack,
             String productName, String strength, String manufacturer) {
            this(front, back, shape, colors, lineFront, lineBack, productName, strength, manufacturer, false);
        }
    }
}
