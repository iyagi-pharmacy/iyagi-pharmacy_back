package com.iyagi.iyagipharmacy_back.domain.consultation.service;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import jakarta.annotation.PreDestroy;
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

    record Sanitized(byte[] png, List<String> prefixes, List<PhotoClues.Item> pills, List<String> vectors,
                     List<Integer> reliefPositions) {
        Sanitized(byte[] png, List<String> prefixes, List<PhotoClues.Item> pills, List<String> vectors) {
            this(png, prefixes, pills, vectors, List.of());
        }

        Sanitized(byte[] png, List<String> prefixes) { this(png, prefixes, List.of(), List.of()); }
    }

    private record PillData(List<PhotoClues.Item> pills, List<String> vectors, byte[] preview, List<Integer> reliefPositions) {}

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

    // slot이 요청을 직렬화한다. 파이프가 끊기거나 응답이 지연되면 다음 요청에서 모델을 새로 시작한다.
    private Process worker;

    @PreDestroy
    void close() {
        if (worker != null) worker.destroyForcibly();
    }

    private Sanitized run(byte[] input) {
        boolean local = "local".equals(executable);
        byte[] catalog = local ? vocabulary() : null;
        if (!local && (executable.isBlank() || !Path.of(executable).isAbsolute())) throw new IllegalStateException();
        try {
            if (!local || worker == null || !worker.isAlive()) {
                var root = Path.of("").toAbsolutePath();
                var builder = local ? new ProcessBuilder(root.resolve(".venv-photo/bin/python").toString(), "-I", "-B",
                        root.resolve("scripts/redact-photo.py").toString(), "--worker") : new ProcessBuilder(executable);
                builder.environment().clear();
                worker = builder.redirectError(ProcessBuilder.Redirect.DISCARD).start();
            }
            var process = worker;
            var response = new FutureTask<byte[]>(() -> {
                if (local) return request(process, catalog, input);
                // 외부 실행 파일은 기존처럼 EOF까지 한 장을 읽고 PNG 한 장을 반환한다.
                try (var out = process.getOutputStream()) {
                    out.write(input);
                }
                var data = process.getInputStream().readNBytes(10 * 1024 * 1024 + 1);
                if (process.waitFor() != 0) throw new IOException();
                return data;
            });
            Thread.startVirtualThread(response);
            byte[] data = response.get(30, TimeUnit.SECONDS);
            if (local && data.length == 0) throw new Unreadable();
            return decode(data, local);
        } catch (InterruptedException e) {
            close();
            Thread.currentThread().interrupt();
            throw new IllegalStateException();
        } catch (IOException | ExecutionException | TimeoutException e) {
            close();
            throw new IllegalStateException();
        } finally {
            if (!local) close();
        }
    }

    private byte[] request(Process process, byte[] catalog, byte[] input) throws IOException {
        var out = new DataOutputStream(process.getOutputStream());
        out.writeInt(catalog.length);
        out.writeInt(input.length);
        out.write(catalog);
        out.write(input);
        out.flush();
        var in = new DataInputStream(process.getInputStream());
        int size = in.readInt();
        if (size < 0 || size > 10 * 1024 * 1024) throw new IOException();
        byte[] result = new byte[size];
        in.readFully(result);
        return result;
    }

    Sanitized decode(byte[] data, boolean local) throws IOException {
        // 로컬 OCR만 JSON을 반환할 수 있다. 기존 외부 실행 파일은 PNG만 허용한다.
        if (local && data.length > 0 && data[0] == '{') {
            if (data.length > 256 * 1024) throw new IOException();
            var parsed = json.readValue(data, PillData.class);
            var pills = parsed.pills();
            if (pills == null || pills.isEmpty() || pills.size() > 5) throw new IOException();
            for (var pill : pills) {
                if (pill == null || pill.shape() == null || !pill.shape().matches("원형|타원형|장방형")
                        || pill.colors() == null || pill.colors().isEmpty() || pill.colors().size() > 2
                        || pill.colors().stream().anyMatch(c -> c == null || !c.matches("하양|분홍|빨강|주황|노랑|초록|파랑|갈색|청록|보라"))
                        || (pill.imprintFront() != null && !pill.imprintFront().matches("[A-Z0-9]{1,8}"))
                        || (pill.lineFront() != null && !"-".equals(pill.lineFront()))
                        || pill.lineBack() != null || pill.imprintBack() != null || pill.productName() != null
                        || pill.strength() != null || pill.manufacturer() != null) throw new IOException();
            }
            var vectors = parsed.vectors() == null ? List.<String>of() : parsed.vectors();
            if (!vectors.isEmpty() && (vectors.size() != pills.size()
                    || vectors.stream().anyMatch(v -> v == null || !v.matches("[A-Za-z0-9+/]{1,4096}={0,2}")))) {
                throw new IOException();
            }
            byte[] preview = parsed.preview() == null ? null : stripMetadata(parsed.preview());
            var positions = parsed.reliefPositions() == null ? List.<Integer>of() : parsed.reliefPositions();
            if (!positions.isEmpty() && (preview == null || positions.stream().distinct().count() != positions.size()
                    || positions.stream().anyMatch(i -> i == null || i < 1 || i > pills.size()
                    || pills.get(i - 1).imprintFront() != null))) throw new IOException();
            return new Sanitized(preview, List.of(), pills, vectors, positions);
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
