package com.iyagi.iyagipharmacy_back.domain.consultation.service;

import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import com.iyagi.iyagipharmacy_back.global.exception.ErrorCode;
import com.iyagi.iyagipharmacy_back.global.storage.FileStorageService;
import java.io.*;
import java.security.*;
import java.sql.Statement;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import static java.nio.charset.StandardCharsets.US_ASCII;
import javax.crypto.*;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

@Service
public class PhotoFiles {
    private final JdbcTemplate db;
    private final FileStorageService storage;
    private final SecretKey secret;

    public PhotoFiles(JdbcTemplate db, FileStorageService storage) throws GeneralSecurityException {
        this.db = db;
        this.storage = storage;
        // 로컬 저장소와 같은 단일 서버에서만 유효하며 재시작 시 미사용 URL은 폐기한다.
        secret = KeyGenerator.getInstance("HmacSHA256").generateKey();
    }

    public record Request(String purpose, String mimeType, int sizeBytes) {}
    public record Ticket(long fileId, String uploadUrl, OffsetDateTime expiresAt) {}
    private record Photo(long owner, String mime, int size, long expiry, String key, boolean verified) {}

    private static void check(boolean valid) {
        if (!valid) throw new BusinessException(ErrorCode.INVALID_INPUT);
    }

    // 발급 시 신고한 형식과 크기를 저장해 두고 실제 업로드된 이미지와 대조한다.
    public Ticket request(long user, Request input) {
        check("AI_CONSULTATION_PHOTO".equals(input.purpose()) &&
                ("image/jpeg".equals(input.mimeType()) || "image/png".equals(input.mimeType())
                        || "image/webp".equals(input.mimeType()))
                && input.sizeBytes() > 0 && input.sizeBytes() <= 10 * 1024 * 1024);
        var expiry = OffsetDateTime.now().plusMinutes(5).withNano(0);
        var keys = new GeneratedKeyHolder();
        db.update(connection -> {
            var stmt = connection.prepareStatement("""
                    INSERT INTO consultation_photos(user_id, mime, size_bytes, expires_at) VALUES (?,?,?,?)
                    """, Statement.RETURN_GENERATED_KEYS);
            stmt.setLong(1, user);
            stmt.setString(2, input.mimeType());
            stmt.setInt(3, input.sizeBytes());
            stmt.setLong(4, expiry.toEpochSecond());
            return stmt;
        }, keys);
        long id = keys.getKey().longValue();
        return new Ticket(id, "/api/v1/files/" + id + "/content?signature=" + sign(user, id, expiry.toEpochSecond()), expiry);
    }

    // 사용자 ID, 파일 ID, 만료 시각을 함께 서명해 다른 파일에 서명을 재사용할 수 없게 한다.
    private String sign(long user, long id, long expiry) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(secret);
            return HexFormat.of().formatHex(mac.doFinal((user + ":" + id + ":" + expiry)
                    .getBytes(US_ASCII)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    // 업로드, 완료 확인, 사진 조회에 공통으로 적용하는 소유권 검사다.
    private Photo owned(long user, long id) {
        var photo = db.query("SELECT * FROM consultation_photos WHERE id=?", (r, i) ->
                new Photo(r.getLong("user_id"), r.getString("mime"), r.getInt("size_bytes"),
                        r.getLong("expires_at"), r.getString("storage_key"), r.getBoolean("verified")), id)
                .stream().findFirst().orElseThrow(() -> new BusinessException(ErrorCode.PHOTO_NOT_FOUND));
        if (photo.owner != user) throw new BusinessException(ErrorCode.FORBIDDEN);
        return photo;
    }

    public void upload(long user, long id, String signature, String mime, InputStream input) throws IOException {
        var photo = owned(user, id);
        // 본문을 읽기 전에 URL 사용 여부, 유효기간, 요청 형식과 서명을 확인한다.
        check(photo.key == null && photo.expiry > java.time.Instant.now().getEpochSecond()
                && photo.mime.equals(mime) && signature.length() == 64
                && MessageDigest.isEqual(sign(user, id, photo.expiry).getBytes(US_ASCII), signature.getBytes(US_ASCII)));
        // 신고한 크기보다 최대 한 바이트 더 읽어 본문 전체를 메모리에 올리지 않고도 초과를 감지한다.
        byte[] bytes = input.readNBytes(photo.size + 1);
        validate(photo, bytes);
        String key = storage.store(new Image(bytes, mime), "consultation").storageKey();
        // 동시 전송 중 하나만 채택한다. 저장하는 동안 만료된 URL도 다시 확인한다.
        try {
            check(db.update("""
                    UPDATE consultation_photos SET storage_key=?
                    WHERE id=? AND storage_key IS NULL AND expires_at>?
                    """, key, id, java.time.Instant.now().getEpochSecond()) == 1);
        } catch (RuntimeException failure) {
            // DB에 연결하지 못한 파일은 디스크에 남지 않도록 정리한다.
            storage.delete(key);
            throw failure;
        }
    }

    // 저장소에서 실제 파일을 다시 읽고 검증에 성공한 경우에만 완료 상태로 변경한다.
    @Transactional
    public void complete(long user, long id) {
        read(owned(user, id));
        db.update("UPDATE consultation_photos SET verified=TRUE WHERE id=?", id);
    }

    // 상담에서 사진을 사용할 때는 완료 여부와 현재 파일의 유효성을 모두 확인한다.
    public byte[] verified(long user, long id) {
        var photo = owned(user, id);
        check(photo.verified);
        return read(photo);
    }

    private byte[] read(Photo photo) {
        check(photo.key != null);
        try (var input = storage.load(photo.key).getInputStream()) {
            byte[] bytes = input.readNBytes(photo.size + 1);
            validate(photo, bytes);
            return bytes;
        } catch (IOException | BusinessException e) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }
    }

    private static void validate(Photo photo, byte[] bytes) {
        check(bytes.length == photo.size);
        try (var stream = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            // 파일 내용에서 감지한 이미지 형식과 업로드 요청의 MIME 타입을 비교한다.
            var readers = ImageIO.getImageReaders(stream);
            check(readers.hasNext());
            var reader = readers.next();
            try {
                reader.setInput(stream, true, true);
                check(photo.mime.equalsIgnoreCase("image/" + reader.getFormatName()));
                // 압축 파일이 작아도 디코딩 시 메모리를 과도하게 사용할 수 있어 픽셀 수를 먼저 제한한다.
                check((long)reader.getWidth(0) * reader.getHeight(0) <= 16_000_000);
                // 헤더만 정상인 손상 파일을 걸러내기 위해 실제로 이미지를 디코딩한다.
                reader.read(0).flush();
            } finally {
                reader.dispose();
            }
        } catch (IOException | IllegalArgumentException e) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }
    }

    // PUT 본문으로 받은 바이트를 기존 파일 저장 서비스의 MultipartFile 형식으로 감싼다.
    private record Image(byte[] bytes, String mime) implements MultipartFile {
        public String getName() { return "photo"; }
        public String getOriginalFilename() { return "photo"; }
        public String getContentType() { return mime; }
        public boolean isEmpty() { return bytes.length == 0; }
        public long getSize() { return bytes.length; }
        public byte[] getBytes() { return bytes; }
        public InputStream getInputStream() { return new ByteArrayInputStream(bytes); }
        public void transferTo(File dest) throws IOException { java.nio.file.Files.write(dest.toPath(), bytes); }
    }
}
