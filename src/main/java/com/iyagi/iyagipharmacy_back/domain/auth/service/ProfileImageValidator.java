package com.iyagi.iyagipharmacy_back.domain.auth.service;

import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import com.iyagi.iyagipharmacy_back.global.exception.ErrorCode;
import java.io.IOException;
import java.util.Locale;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.MemoryCacheImageInputStream;
import org.springframework.http.MediaType;
import org.springframework.web.multipart.MultipartFile;

/** 프로필 이미지의 용량, 파일 형식, 실제 디코딩 가능 여부를 검사한다. */
final class ProfileImageValidator {

    private static final long MAX_BYTES = 5L * 1024 * 1024;
    // 압축 전 용량이 작아도 해상도가 너무 크면 디코딩 메모리를 많이 사용할 수 있다.
    private static final long MAX_PIXELS = 16_000_000;

    private ProfileImageValidator() {
    }

    /** 확장자와 선언된 MIME 유형을 확인한 뒤, 파일 내용이 실제 JPG 또는 PNG인지 확인한다. */
    static void validate(MultipartFile file) {
        if (file.getSize() > MAX_BYTES) {
            throw new BusinessException(ErrorCode.UPLOAD_TOO_LARGE);
        }
        String originalName = file.getOriginalFilename();
        String name = originalName == null ? "" : originalName.toLowerCase(Locale.ROOT);
        String format;
        if (name.endsWith(".png") && MediaType.IMAGE_PNG_VALUE.equalsIgnoreCase(file.getContentType())) {
            format = "png";
        } else if ((name.endsWith(".jpg") || name.endsWith(".jpeg"))
                && MediaType.IMAGE_JPEG_VALUE.equalsIgnoreCase(file.getContentType())) {
            format = "jpeg";
        } else {
            throw new BusinessException(ErrorCode.INVALID_PROFILE_IMAGE);
        }

        if (file.isEmpty()) {
            throw new BusinessException(ErrorCode.INVALID_PROFILE_IMAGE);
        }
        try (var bytes = file.getInputStream(); var image = new MemoryCacheImageInputStream(bytes)) {
            var readers = ImageIO.getImageReaders(image);
            if (!readers.hasNext()) {
                throw new BusinessException(ErrorCode.INVALID_PROFILE_IMAGE);
            }
            ImageReader reader = readers.next();
            try {
                // 확장자나 Content-Type을 바꿔 보낸 파일도 걸러낼 수 있도록 디코더로 확인한다.
                reader.setInput(image, true, true);
                if (!format.equalsIgnoreCase(reader.getFormatName())
                        || (long) reader.getWidth(0) * reader.getHeight(0) > MAX_PIXELS) {
                    throw new BusinessException(ErrorCode.INVALID_PROFILE_IMAGE);
                }
                // 헤더만 정상인 손상 파일을 거절하기 위해 첫 이미지를 실제로 디코딩한다.
                reader.read(0).flush();
            } finally {
                reader.dispose();
            }
        } catch (IOException | IllegalArgumentException exception) {
            throw new BusinessException(ErrorCode.INVALID_PROFILE_IMAGE);
        }
    }
}
