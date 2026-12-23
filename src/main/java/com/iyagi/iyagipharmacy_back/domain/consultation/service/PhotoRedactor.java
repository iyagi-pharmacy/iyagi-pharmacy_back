package com.iyagi.iyagipharmacy_back.domain.consultation.service;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

// 기본 OCR은 로컬에서 실행한다. 명시적으로 지정한 외부 실행 파일은 기존 이미지 입출력 규약을 유지한다.
@Component
class PhotoRedactor {
    private final String executable;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    // EasyOCR 프로세스가 동시에 여러 개 뜨면 모델 메모리도 그만큼 늘어난다.
    private final Semaphore slot = new Semaphore(1);

    PhotoRedactor(@Value("${app.photo.redactor:local}") String executable, JdbcTemplate db, ObjectMapper json) {
        this.executable = executable;
        this.db = db;
        this.json = json;
    }

    static final class Unreadable extends RuntimeException {}

    record Sanitized(byte[] png, List<String> prefixes, List<PhotoClues.Item> pills) {
        Sanitized(byte[] png, List<String> prefixes) { this(png, prefixes, List.of()); }
    }

    private record PillData(List<PhotoClues.Item> pills) {}

    Sanitized sanitize(byte[] input) {
        if (!slot.tryAcquire()) throw new IllegalStateException("사진 분석이 진행 중입니다.");
        try {
            return run(input);
        } finally {
            slot.release();
        }
    }

    // 허가 품목명과 낱알 각인만 허용한다. OCR에 계정 정보나 DB 접속 권한을 주지 않는다.
    private byte[] vocabulary() {
        var rows = db.query("""
                SELECT name, manufacturer, imprint_front, imprint_back FROM drug_products
                WHERE source_url LIKE 'https://nedrug.mfds.go.kr/pbp/CCBBB01/getItemDetail?itemSeq=%'
                """, (r, i) -> new String[]{r.getString(1), r.getString(2), r.getString(3), r.getString(4)});
        if (rows.isEmpty()) throw new PhotoIdentification.EvidenceUnavailable();
        return json.writeValueAsBytes(rows);
    }

    private Sanitized run(byte[] input) {
        boolean local = "local".equals(executable);
        ProcessBuilder builder;
        if (local) {
            var root = Path.of("").toAbsolutePath();
            builder = new ProcessBuilder(root.resolve(".venv-photo/bin/python").toString(), "-I", "-B",
                    root.resolve("scripts/redact-photo.py").toString());
        } else {
            if (executable.isBlank() || !Path.of(executable).isAbsolute()) throw new IllegalStateException();
            builder = new ProcessBuilder(executable);
        }
        builder.redirectError(ProcessBuilder.Redirect.DISCARD);
        builder.environment().clear();
        byte[] catalog = local ? vocabulary() : null;
        try {
            var process = builder.start();
            try {
                var writer = new FutureTask<Void>(() -> {
                    try (var out = process.getOutputStream()) {
                        if (catalog != null) {
                            out.write(catalog);
                            out.write('\n');
                        }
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
                if (!process.waitFor(30, TimeUnit.SECONDS)) throw new IllegalStateException();
                if (local && process.exitValue() == 3) throw new Unreadable();
                if (process.exitValue() != 0) throw new IllegalStateException();
                writer.get(1, TimeUnit.SECONDS);
                return decode(reader.get(1, TimeUnit.SECONDS), local);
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

    Sanitized decode(byte[] data, boolean local) throws IOException {
        // 로컬 OCR만 JSON을 반환할 수 있다. 기존 외부 실행 파일은 PNG만 허용한다.
        if (local && data.length > 0 && data[0] == '{') {
            if (data.length > 2048) throw new IOException();
            var pills = json.readValue(data, PillData.class).pills();
            if (pills == null || pills.isEmpty() || pills.size() > 5) throw new IOException();
            for (var pill : pills) {
                if (pill == null || pill.shape() == null || !pill.shape().matches("원형|타원형|장방형")
                        || pill.colors() == null || pill.colors().isEmpty() || pill.colors().size() > 2
                        || pill.colors().stream().anyMatch(c -> c == null || !c.matches("하양|분홍|빨강|주황|노랑|초록|파랑"))
                        || (pill.imprintFront() != null && !pill.imprintFront().matches("[A-Z0-9]{1,8}"))
                        || (pill.lineFront() != null && !"-".equals(pill.lineFront()))
                        || pill.lineBack() != null || pill.imprintBack() != null || pill.productName() != null
                        || pill.strength() != null || pill.manufacturer() != null) throw new IOException();
            }
            return new Sanitized(null, List.of(), pills);
        }
        if (local && data.length > 0 && data[0] == '[') {
            if (data.length > 1024) throw new IOException();
            var prefixes = json.readValue(data, String[].class);
            if (prefixes.length == 0 || prefixes.length > 5) throw new IOException();
            for (String prefix : prefixes) {
                if (prefix == null || !prefix.matches("[가-힣A-Z]{3,29}[0-9]?")) throw new IOException();
            }
            return new Sanitized(null, List.of(prefixes));
        }
        return new Sanitized(stripMetadata(data), List.of());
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
