package com.iyagi.iyagipharmacy_back.global.storage;

import org.springframework.web.multipart.MultipartFile;
import org.springframework.core.io.Resource;

public interface FileStorageService {

    StoredFile store(MultipartFile file, String directory);

    void delete(String storageKey);

    /** 인증을 마친 호출자에게 저장된 파일을 읽기 전용으로 제공한다. */
    Resource load(String storageKey);
}
