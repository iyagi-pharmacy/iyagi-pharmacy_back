package com.iyagi.iyagipharmacy_back.global.storage;

public record StoredFile(
        String storageKey,
        String originalFilename,
        String contentType,
        long size
) {
}
