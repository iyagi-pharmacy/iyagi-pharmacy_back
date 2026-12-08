package com.iyagi.iyagipharmacy_back.global.storage;

import org.springframework.web.multipart.MultipartFile;

public interface FileStorageService {

    StoredFile store(MultipartFile file, String directory);

    void delete(String storageKey);
}
