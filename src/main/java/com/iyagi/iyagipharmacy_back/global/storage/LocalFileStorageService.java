package com.iyagi.iyagipharmacy_back.global.storage;

import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import com.iyagi.iyagipharmacy_back.global.exception.ErrorCode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.core.io.Resource;
import org.springframework.core.io.UrlResource;

/** 업로드 파일을 서버의 로컬 디스크에 두고, DB에 저장할 상대 키를 반환한다. */
@Service
public class LocalFileStorageService implements FileStorageService {

    private static final Logger log = LoggerFactory.getLogger(LocalFileStorageService.class);
    private final Path root;

    public LocalFileStorageService(@Value("${app.storage.root:./storage}") Path root) {
        this.root = root.toAbsolutePath().normalize();
    }

    /** 임시 파일에 먼저 쓰고, 기록을 마친 파일만 최종 이름으로 이동한다. */
    @Override
    public StoredFile store(MultipartFile file, String directory) {
        Path folder = resolve(directory);
        String contentType = file.getContentType();
        String extension = switch (contentType == null ? "" : contentType.toLowerCase(Locale.ROOT)) {
            case "image/jpeg" -> ".jpg";
            case "image/png" -> ".png";
            case "image/webp" -> ".webp";
            case "application/pdf" -> ".pdf";
            default -> "";
        };
        // 원본 파일명을 경로에 사용하지 않아 이름 충돌과 파일명에 의한 경로 조작을 피한다.
        String filename = UUID.randomUUID() + extension;
        Path temporary = null;
        try {
            Files.createDirectories(folder);
            temporary = Files.createTempFile(folder, "upload-", ".part");
            try (var input = file.getInputStream()) {
                Files.copy(input, temporary, StandardCopyOption.REPLACE_EXISTING);
            }
            Files.move(temporary, folder.resolve(filename));
            return new StoredFile(directory + "/" + filename, file.getOriginalFilename(), contentType, file.getSize());
        } catch (IOException exception) {
            log.error("Failed to store an uploaded file", exception);
            if (temporary != null) {
                remove(temporary);
            }
            throw new BusinessException(ErrorCode.INTERNAL_SERVER_ERROR);
        }
    }

    /** 저장 키에 해당하는 파일을 지운다. 이미 없는 파일은 삭제할 필요가 없다. */
    @Override
    public void delete(String storageKey) {
        remove(resolve(storageKey));
    }

    /** 저장 루트 안의 일반 파일만 다운로드 리소스로 반환한다. */
    @Override
    public Resource load(String storageKey) {
        Path path = resolve(storageKey);
        if (!Files.isRegularFile(path)) {
            throw new BusinessException(ErrorCode.PARTNERSHIP_DOCUMENT_NOT_FOUND);
        }
        try {
            return new UrlResource(path.toUri());
        } catch (java.net.MalformedURLException exception) {
            throw new BusinessException(ErrorCode.INTERNAL_SERVER_ERROR);
        }
    }

    /** 정규화한 경로가 저장소 루트 밖을 가리키면 거절한다. */
    private Path resolve(String relativePath) {
        Path target = root.resolve(relativePath).normalize();
        if (!target.startsWith(root) || target.equals(root)) {
            throw new IllegalArgumentException("File path must be inside the storage root");
        }
        return target;
    }

    /** 파일 정리에 실패한 경우 운영 로그에 기록한다. */
    private void remove(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException exception) {
            log.error("Failed to remove an uploaded file", exception);
        }
    }
}
