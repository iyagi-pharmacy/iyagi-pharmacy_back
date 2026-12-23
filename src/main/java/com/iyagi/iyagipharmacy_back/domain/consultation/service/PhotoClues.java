package com.iyagi.iyagipharmacy_back.domain.consultation.service;

import java.util.List;

// 한 항목에는 한 낱알 또는 한 품목 줄에서 읽은 단서만 담는다.
record PhotoClues(Kind imageType, List<Item> items) {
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
