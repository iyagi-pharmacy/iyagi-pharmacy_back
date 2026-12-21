package com.iyagi.iyagipharmacy_back.domain.consultation.service;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

// 운영자가 지정한 로컬 비식별화 프로그램만 사용한다. 표준 입력은 사진, 표준 출력은 비식별 PNG 한 장이다.
@Component
class PhotoRedactor {
    private final String executable;

    PhotoRedactor(@Value("${app.photo.redactor:}") String executable) {
        this.executable = executable;
    }

    byte[] sanitize(byte[] input) {
        if (executable.isBlank() || !java.nio.file.Path.of(executable).isAbsolute()) {
            throw new IllegalStateException("상담 사진 비식별화 설정이 필요합니다.");
        }
        // 파일명, DB 비밀번호, API 키를 자식 프로세스에 전달하지 않는다.
        var builder = new ProcessBuilder(executable).redirectError(ProcessBuilder.Redirect.DISCARD);
        builder.environment().clear();
        try {
            var process = builder.start();
            try {
                var writer = new FutureTask<Void>(() -> {
                    try (var out = process.getOutputStream()) {
                        out.write(input);
                    }
                    return null;
                });
                var reader = new FutureTask<byte[]>(() -> {
                    try (var in = process.getInputStream()) {
                        return in.readNBytes(10 * 1024 * 1024 + 1);
                    }
                });
                Thread.startVirtualThread(writer);
                Thread.startVirtualThread(reader);
                if (!process.waitFor(30, TimeUnit.SECONDS) || process.exitValue() != 0) {
                    throw new IllegalStateException();
                }
                writer.get(1, TimeUnit.SECONDS);
                return stripMetadata(reader.get(1, TimeUnit.SECONDS));
            } finally {
                if (process.isAlive()) process.destroyForcibly();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException();
        } catch (IOException | ExecutionException | TimeoutException e) {
            throw new IllegalStateException();
        }
    }

    // 전처리 결과를 다시 인코딩해 위치, 촬영 장치 등 원본 메타데이터가 모델로 넘어가지 않게 한다.
    private byte[] stripMetadata(byte[] data) throws IOException {
        if (data.length > 10 * 1024 * 1024) throw new IOException();
        try (var stream = new MemoryCacheImageInputStream(new ByteArrayInputStream(data))) {
            var reader = ImageIO.getImageReadersByFormatName("png").next();
            try {
                reader.setInput(stream, true, true);
                if ((long) reader.getWidth(0) * reader.getHeight(0) > 16_000_000) throw new IOException();
                var output = new ByteArrayOutputStream();
                try (var imageOut = new javax.imageio.stream.MemoryCacheImageOutputStream(output)) {
                    if (!ImageIO.write(reader.read(0), "png", imageOut)) throw new IOException();
                }
                return output.toByteArray();
            } finally {
                reader.dispose();
            }
        }
    }
}
