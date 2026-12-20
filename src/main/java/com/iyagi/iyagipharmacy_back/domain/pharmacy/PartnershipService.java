package com.iyagi.iyagipharmacy_back.domain.pharmacy;

import com.iyagi.iyagipharmacy_back.domain.user.entity.User;
import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import com.iyagi.iyagipharmacy_back.global.exception.ErrorCode;
import com.iyagi.iyagipharmacy_back.global.storage.FileStorageService;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.PreparedStatement;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.ObjectMapper;

/** 신청 서류, 심사 상태와 승인된 약국·담당 계정의 일관성을 관리한다. */
@Service
public class PartnershipService {
    private static final long MAX_FILE_BYTES = 5L * 1024 * 1024;
    private final JdbcTemplate jdbc;
    private final FileStorageService storage;
    private final ObjectMapper json;

    public PartnershipService(JdbcTemplate jdbc, FileStorageService storage, ObjectMapper json) {
        this.jdbc = jdbc;
        this.storage = storage;
        this.json = json;
    }

    /** 신청자의 기존 약국·대기 신청을 확인하고 서류 두 장과 신청 행을 저장한다. */
    @Transactional
    public Application apply(User user, PartnershipController.ApplicationRequest request,
                             MultipartFile license, MultipartFile registration) {
        if (user.getRole() != User.Role.CONSUMER || !request.ownerConfirmed()) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        validate(request);
        validateFile(license);
        validateFile(registration);
        // 동일 계정의 동시 신청은 사용자 행 잠금으로 직렬화한다.
        jdbc.queryForObject("SELECT id FROM users WHERE id = ? FOR UPDATE", Long.class, user.getId());
        String registeredName = jdbc.queryForObject("SELECT full_name FROM users WHERE id = ?", String.class, user.getId());
        if (!request.ownerName().strip().equals(registeredName)) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }
        // 해지된 약국은 마지막 신청이 해당 약국의 해지인 기존 개설자에게만 재신청을 허용한다.
        List<String> existingPharmacy = jdbc.query("""
                SELECT partnership_status FROM pharmacies WHERE external_code = ? FOR UPDATE
                """, (rs, row) -> rs.getString(1), request.externalCode());
        List<ApplicationState> latest = jdbc.query("""
                SELECT status, external_code FROM pharmacy_partnership_applications
                WHERE applicant_user_id = ? ORDER BY id DESC LIMIT 1
                """, (rs, row) -> new ApplicationState(rs.getString("status"), rs.getString("external_code")),
                user.getId());
        boolean formerOwner = !latest.isEmpty() && "TERMINATED".equals(latest.getFirst().status())
                && request.externalCode().equals(latest.getFirst().externalCode());
        if (count("SELECT COUNT(*) FROM pharmacy_partnership_applications WHERE applicant_user_id = ? AND status = 'PENDING'",
                user.getId()) > 0 || count("SELECT COUNT(*) FROM pharmacies WHERE staff_user_id = ? AND partnership_status = 'APPROVED'",
                user.getId()) > 0
                || !existingPharmacy.isEmpty() && (!"TERMINATED".equals(existingPharmacy.getFirst()) || !formerOwner)
                || count("SELECT COUNT(*) FROM pharmacy_partnership_applications WHERE external_code = ? AND status = 'PENDING'",
                request.externalCode()) > 0) {
            throw new BusinessException(ErrorCode.PARTNERSHIP_DUPLICATE);
        }

        String licenseKey = storeForTransaction(license);
        String registrationKey = storeForTransaction(registration);
        String hours = json.writeValueAsString(request.openingHours());
        var key = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO pharmacy_partnership_applications
                    (applicant_user_id, external_code, pharmacy_name, pharmacy_address, pharmacy_phone,
                     opening_hours, owner_name, pharmacist_license_number, pharmacist_license_storage_key,
                     pharmacy_registration_storage_key, status)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'PENDING')
                    """, new String[] {"id"});
            statement.setLong(1, user.getId());
            statement.setString(2, request.externalCode());
            statement.setString(3, request.pharmacyName().strip());
            statement.setString(4, request.pharmacyAddress().strip());
            statement.setString(5, request.pharmacyPhone().strip());
            statement.setString(6, hours);
            statement.setString(7, request.ownerName().strip());
            statement.setString(8, request.pharmacistLicenseNumber().strip());
            statement.setString(9, licenseKey);
            statement.setString(10, registrationKey);
            return statement;
        }, key);
        return find(key.getKey().longValue());
    }

    /** 가장 최근 신청을 조회한다. 다른 사용자의 서류 저장 키는 응답하지 않는다. */
    @Transactional(readOnly = true)
    public Application mine(long userId) {
        List<Application> rows = jdbc.query("""
                SELECT id, applicant_user_id, external_code, pharmacy_name, pharmacy_address, pharmacy_phone,
                       opening_hours, owner_name, pharmacist_license_number, status, submitted_at, reviewed_at,
                       rejection_reason, pharmacist_license_storage_key, pharmacy_registration_storage_key
                FROM pharmacy_partnership_applications WHERE applicant_user_id = ? ORDER BY id DESC LIMIT 1
                """, (rs, row) -> map(rs), userId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** 대기·반려 상태의 본인 신청을 수정하고 새로 제출한 증빙 파일만 교체한다. */
    @Transactional
    public Application resubmit(User user, PartnershipController.ApplicationRequest request,
                                MultipartFile license, MultipartFile registration) {
        if (user.getRole() != User.Role.CONSUMER || !request.ownerConfirmed()) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        validate(request);
        if (license != null) validateFile(license);
        if (registration != null) validateFile(registration);

        // 동일 계정의 최초 신청·재신청을 직렬화하고, 관리자 심사와도 같은 신청 행에서 충돌하지 않게 한다.
        jdbc.queryForObject("SELECT id FROM users WHERE id = ? FOR UPDATE", Long.class, user.getId());
        List<RejectedApplication> rows = jdbc.query("""
                SELECT id, status, pharmacist_license_storage_key, pharmacy_registration_storage_key
                FROM pharmacy_partnership_applications
                WHERE applicant_user_id = ? ORDER BY id DESC LIMIT 1 FOR UPDATE
                """, (rs, index) -> new RejectedApplication(rs.getLong("id"), rs.getString("status"),
                rs.getString("pharmacist_license_storage_key"), rs.getString("pharmacy_registration_storage_key")),
                user.getId());
        if (rows.isEmpty()) throw new BusinessException(ErrorCode.PARTNERSHIP_NOT_FOUND);
        RejectedApplication previous = rows.getFirst();
        if (!"REJECTED".equals(previous.status()) && !"PENDING".equals(previous.status())) {
            throw new BusinessException(ErrorCode.PARTNERSHIP_INVALID_STATE);
        }

        String registeredName = jdbc.queryForObject("SELECT full_name FROM users WHERE id = ?", String.class, user.getId());
        if (!request.ownerName().strip().equals(registeredName)) throw new BusinessException(ErrorCode.INVALID_INPUT);
        if (count("""
                SELECT COUNT(*) FROM pharmacies p WHERE p.external_code = ?
                AND (p.partnership_status <> 'TERMINATED' OR NOT EXISTS (
                    SELECT 1 FROM pharmacy_partnership_applications a
                    WHERE a.external_code = p.external_code AND a.applicant_user_id = ? AND a.status = 'TERMINATED'))
                """, request.externalCode(), user.getId()) > 0
                || count("SELECT COUNT(*) FROM pharmacies WHERE staff_user_id = ? AND partnership_status = 'APPROVED'",
                user.getId()) > 0
                || count("""
                        SELECT COUNT(*) FROM pharmacy_partnership_applications
                        WHERE external_code = ? AND status = 'PENDING' AND id <> ?
                        """, request.externalCode(), previous.id()) > 0) {
            throw new BusinessException(ErrorCode.PARTNERSHIP_DUPLICATE);
        }

        String licenseKey = license == null ? previous.licenseKey() : storeForTransaction(license);
        String registrationKey = registration == null ? previous.registrationKey() : storeForTransaction(registration);
        int updated = jdbc.update("""
                UPDATE pharmacy_partnership_applications
                SET external_code = ?, pharmacy_name = ?, pharmacy_address = ?, pharmacy_phone = ?,
                    opening_hours = ?, owner_name = ?, pharmacist_license_number = ?,
                    pharmacist_license_storage_key = ?, pharmacy_registration_storage_key = ?,
                    submitted_at = CASE WHEN ? THEN NOW(6) ELSE submitted_at END,
                    status = 'PENDING', reviewed_at = NULL, rejection_reason = NULL
                WHERE id = ? AND applicant_user_id = ? AND status IN ('PENDING', 'REJECTED')
                """, request.externalCode(), request.pharmacyName().strip(), request.pharmacyAddress().strip(),
                request.pharmacyPhone().strip(), json.writeValueAsString(request.openingHours()),
                request.ownerName().strip(), request.pharmacistLicenseNumber().strip(), licenseKey, registrationKey,
                "REJECTED".equals(previous.status()), previous.id(), user.getId());
        if (updated != 1) throw new BusinessException(ErrorCode.PARTNERSHIP_INVALID_STATE);
        // 새 파일을 성공적으로 연결한 뒤에만 이전 파일을 지운다.
        if (license != null && !licenseKey.equals(previous.licenseKey())) deleteAfterCommit(previous.licenseKey());
        if (registration != null && !registrationKey.equals(previous.registrationKey())) {
            deleteAfterCommit(previous.registrationKey());
        }
        return find(previous.id());
    }

    /** 승인 전 본인의 신청 이력과 서류를 삭제해 다시 신청 가능한 상태로 되돌린다. */
    @Transactional
    public void cancel(User user) {
        if (user.getRole() != User.Role.CONSUMER) throw new BusinessException(ErrorCode.FORBIDDEN);
        jdbc.queryForObject("SELECT id FROM users WHERE id = ? FOR UPDATE", Long.class, user.getId());
        // 오래된 반려 행이 남아 있으면 최신 행만 지운 뒤 이전 신청이 다시 보일 수 있어 모두 잠근다.
        List<RejectedApplication> rows = jdbc.query("""
                SELECT id, status, pharmacist_license_storage_key, pharmacy_registration_storage_key
                FROM pharmacy_partnership_applications WHERE applicant_user_id = ? ORDER BY id DESC FOR UPDATE
                """, (rs, index) -> new RejectedApplication(rs.getLong("id"), rs.getString("status"),
                rs.getString("pharmacist_license_storage_key"), rs.getString("pharmacy_registration_storage_key")),
                user.getId());
        if (rows.isEmpty()) throw new BusinessException(ErrorCode.PARTNERSHIP_NOT_FOUND);
        if (rows.stream().anyMatch(row -> "APPROVED".equals(row.status()))
                || !Set.of("PENDING", "REJECTED").contains(rows.getFirst().status())) {
            throw new BusinessException(ErrorCode.PARTNERSHIP_INVALID_STATE);
        }
        int deleted = jdbc.update("""
                DELETE FROM pharmacy_partnership_applications
                WHERE applicant_user_id = ? AND status IN ('PENDING', 'REJECTED')
                """, user.getId());
        if (deleted != rows.size()) throw new BusinessException(ErrorCode.PARTNERSHIP_INVALID_STATE);
        // DB 삭제가 롤백되면 기존 서류를 유지하고, 확정된 뒤에만 파일을 지운다.
        rows.stream().flatMap(row -> java.util.stream.Stream.of(row.licenseKey(), row.registrationKey()))
                .filter(key -> key != null && !key.isBlank()).distinct().forEach(this::deleteAfterCommit);
    }

    /** 진행 중 예약이 없는 담당 약국만 해지하고 신청·예약 기록은 보존한다. */
    @Transactional
    public Application terminate(User user) {
        if (user.getRole() != User.Role.PHARMACY_STAFF) throw new BusinessException(ErrorCode.FORBIDDEN);
        // 승인과 동일하게 사용자 행을 먼저 잠가 계정의 역할 변경을 직렬화한다.
        jdbc.queryForObject("SELECT id FROM users WHERE id = ? FOR UPDATE", Long.class, user.getId());
        List<LinkedPharmacy> pharmacies = jdbc.query("""
                SELECT id, external_code FROM pharmacies
                WHERE staff_user_id = ? AND partnership_status = 'APPROVED' FOR UPDATE
                """, (rs, row) -> new LinkedPharmacy(rs.getLong("id"), rs.getString("external_code")), user.getId());
        if (pharmacies.size() != 1) throw new BusinessException(ErrorCode.PARTNERSHIP_INVALID_STATE);
        LinkedPharmacy pharmacy = pharmacies.getFirst();
        if (count("SELECT COUNT(*) FROM pickup_reservations WHERE pharmacy_id = ? AND status <> 'COMPLETED'",
                pharmacy.id()) > 0) {
            throw new BusinessException(ErrorCode.PARTNERSHIP_ACTIVE_RESERVATIONS);
        }
        List<Long> applications = jdbc.query("""
                SELECT id FROM pharmacy_partnership_applications
                WHERE applicant_user_id = ? AND external_code = ? AND status = 'APPROVED' FOR UPDATE
                """, (rs, row) -> rs.getLong(1), user.getId(), pharmacy.externalCode());
        if (applications.size() != 1) throw new BusinessException(ErrorCode.PARTNERSHIP_INVALID_STATE);
        // 약국 행과 신청 행을 남겨 기존 예약·심사 이력을 조회할 수 있게 한다.
        int updated = jdbc.update("""
                UPDATE pharmacies SET partnership_status = 'TERMINATED', staff_user_id = NULL
                WHERE id = ? AND staff_user_id = ? AND partnership_status = 'APPROVED'
                """, pharmacy.id(), user.getId());
        if (updated != 1) throw new BusinessException(ErrorCode.PARTNERSHIP_INVALID_STATE);
        jdbc.update("UPDATE pharmacy_partnership_applications SET status = 'TERMINATED' WHERE id = ? AND status = 'APPROVED'",
                applications.getFirst());
        jdbc.update("UPDATE users SET role = 'CONSUMER' WHERE id = ? AND role = 'PHARMACY_STAFF'", user.getId());
        return find(applications.getFirst());
    }

    private record LinkedPharmacy(long id, String externalCode) { }

    private record ApplicationState(String status, String externalCode) { }

    /** 관리자가 상태별로 신청을 조회하며 최신 신청을 먼저 반환한다. */
    @Transactional(readOnly = true)
    public ApplicationPage applications(String status, int page, int size) {
        if (page < 0 || size < 1 || size > 100 || (status != null && !status.isBlank()
                && !Set.of("PENDING", "APPROVED", "REJECTED", "TERMINATED").contains(status))) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }
        String filter = status == null || status.isBlank() ? "" : " WHERE status = ?";
        Object[] args = filter.isEmpty() ? new Object[0] : new Object[] {status};
        long total = count("SELECT COUNT(*) FROM pharmacy_partnership_applications" + filter, args);
        if ((long) page * size > Integer.MAX_VALUE) throw new BusinessException(ErrorCode.INVALID_INPUT);
        Object[] pageArgs = filter.isEmpty() ? new Object[] {size, page * size}
                : new Object[] {status, size, page * size};
        List<ApplicationSummary> content = jdbc.query("""
                SELECT id, pharmacy_name, pharmacy_address, owner_name, status, submitted_at
                FROM pharmacy_partnership_applications
                """ + filter + " ORDER BY submitted_at DESC, id DESC LIMIT ? OFFSET ?",
                (rs, row) -> new ApplicationSummary(rs.getLong("id"), rs.getString("pharmacy_name"),
                        rs.getString("pharmacy_address"), rs.getString("owner_name"), rs.getString("status"),
                        rs.getTimestamp("submitted_at").toLocalDateTime()), pageArgs);
        return new ApplicationPage(content, page, size, total, (total + size - 1) / size);
    }

    /** 관리자가 신청 상태와 개설자 정보를 확인한다. */
    @Transactional(readOnly = true)
    public Application detail(long id) {
        return find(id);
    }

    /** 관리자 심사를 위해 요청한 종류의 증빙 서류만 읽는다. */
    @Transactional(readOnly = true)
    public Resource document(long id, String kind) {
        String column = switch (kind) {
            case "pharmacist-license" -> "pharmacist_license_storage_key";
            case "pharmacy-registration" -> "pharmacy_registration_storage_key";
            default -> throw new BusinessException(ErrorCode.INVALID_INPUT);
        };
        List<String> keys = jdbc.query("SELECT " + column + " FROM pharmacy_partnership_applications WHERE id = ?",
                (rs, row) -> rs.getString(1), id);
        if (keys.isEmpty()) throw new BusinessException(ErrorCode.PARTNERSHIP_NOT_FOUND);
        return storage.load(keys.getFirst());
    }

    /** 동일 신청의 중복 승인을 막고 약국 연결·역할 변경을 원자적으로 수행한다. */
    @Transactional
    public Application approve(long id) {
        // 신청 수정·취소와 같은 순서로 사용자 행을 먼저 잠가 교착 상태를 피한다.
        List<Long> applicants = jdbc.query("SELECT applicant_user_id FROM pharmacy_partnership_applications WHERE id = ?",
                (rs, index) -> rs.getLong(1), id);
        if (applicants.isEmpty()) throw new BusinessException(ErrorCode.PARTNERSHIP_NOT_FOUND);
        jdbc.queryForObject("SELECT id FROM users WHERE id = ? FOR UPDATE", Long.class, applicants.getFirst());
        Application row = locked(id);
        List<LinkedPharmacyState> existing = jdbc.query("""
                SELECT id, partnership_status FROM pharmacies WHERE external_code = ? FOR UPDATE
                """, (rs, index) -> new LinkedPharmacyState(rs.getLong("id"), rs.getString("partnership_status")),
                row.externalCode());
        if (!existing.isEmpty() && (!"TERMINATED".equals(existing.getFirst().status())
                || count("""
                        SELECT COUNT(*) FROM pharmacy_partnership_applications
                        WHERE applicant_user_id = ? AND external_code = ? AND status = 'TERMINATED'
                        """, row.applicantUserId(), row.externalCode()) == 0)) {
            throw new BusinessException(ErrorCode.PHARMACY_EXTERNAL_CODE_DUPLICATED);
        }
        if (count("SELECT COUNT(*) FROM pharmacies WHERE staff_user_id = ? AND partnership_status = 'APPROVED'",
                row.applicantUserId()) > 0)
            throw new BusinessException(ErrorCode.PHARMACY_STAFF_ALREADY_ASSIGNED);
        // 신청에 제출된 면허증 저장 키를 기존 약국 테이블에도 연결한다.
        String licenseKey = jdbc.queryForObject("SELECT pharmacist_license_storage_key FROM pharmacy_partnership_applications WHERE id = ?",
                String.class, id);
        // 이전 테스트 데이터처럼 이미 연결된 PENDING 약국 행은 승인 정보로 갱신한다.
        try {
        if (!existing.isEmpty()) {
            // 이전 예약이 참조하는 약국 ID를 유지하면서 새 신청 정보와 담당자를 반영한다.
            jdbc.update("""
                    UPDATE pharmacies SET name = ?, address = ?, phone = ?, opening_hours = ?,
                        staff_user_id = ?, partnership_status = 'APPROVED', license_storage_key = ?,
                        application_submitted_at = ?
                    WHERE id = ? AND partnership_status = 'TERMINATED'
                    """, row.pharmacyName(), row.pharmacyAddress(), row.pharmacyPhone(),
                    json.writeValueAsString(row.openingHours()), row.applicantUserId(), licenseKey,
                    row.submittedAt(), existing.getFirst().id());
        } else if (count("SELECT COUNT(*) FROM pharmacies WHERE staff_user_id = ? AND partnership_status = 'PENDING'",
                row.applicantUserId()) > 0) {
            jdbc.update("""
                    UPDATE pharmacies SET external_code = ?, name = ?, address = ?, phone = ?,
                        opening_hours = ?, partnership_status = 'APPROVED', license_storage_key = ?,
                        application_submitted_at = ?
                    WHERE staff_user_id = ? AND partnership_status = 'PENDING'
                    """, row.externalCode(), row.pharmacyName(), row.pharmacyAddress(), row.pharmacyPhone(),
                    json.writeValueAsString(row.openingHours()), licenseKey, row.submittedAt(), row.applicantUserId());
        } else {
            jdbc.update("""
                    INSERT INTO pharmacies (external_code, name, address, phone, opening_hours, staff_user_id,
                                            partnership_status, license_storage_key, application_submitted_at)
                    SELECT external_code, pharmacy_name, pharmacy_address, pharmacy_phone, opening_hours,
                           applicant_user_id, 'APPROVED', ?, submitted_at
                    FROM pharmacy_partnership_applications WHERE id = ?
                    """, licenseKey, id);
        }
        } catch (DataIntegrityViolationException exception) {
            // 서로 다른 신청을 동시에 승인해도 DB의 고유 키가 두 번째 승인을 막는다.
            throw new BusinessException(ErrorCode.PHARMACY_EXTERNAL_CODE_DUPLICATED);
        }
        jdbc.update("UPDATE users SET role = 'PHARMACY_STAFF' WHERE id = ?", row.applicantUserId());
        jdbc.update("UPDATE pharmacy_partnership_applications SET status = 'APPROVED', reviewed_at = NOW(6) WHERE id = ?", id);
        return find(id);
    }

    private record LinkedPharmacyState(long id, String status) { }

    /** 심사 대기 중인 신청만 반려하고 사유를 기록한다. */
    @Transactional
    public Application reject(long id, String reason) {
        locked(id);
        if (reason == null || reason.isBlank() || reason.length() > 500) {
            throw new BusinessException(ErrorCode.REJECTION_REASON_REQUIRED);
        }
        jdbc.update("""
                UPDATE pharmacy_partnership_applications
                SET status = 'REJECTED', reviewed_at = NOW(6), rejection_reason = ? WHERE id = ?
                """, reason.strip(), id);
        return find(id);
    }

    /** 입력 크기, 장소 ID, 영업시간 구조를 서버에서 다시 검사한다. */
    private void validate(PartnershipController.ApplicationRequest request) {
        if (!request.externalCode().matches("[0-9]{1,80}")
                || tooLong(request.pharmacyName(), 200) || tooLong(request.pharmacyAddress(), 500)
                || tooLong(request.pharmacyPhone(), 32) || tooLong(request.ownerName(), 100)
                || tooLong(request.pharmacistLicenseNumber(), 50)
                || !request.pharmacyPhone().matches("[0-9+() -]{8,32}")
                || request.openingHours().isEmpty() || request.openingHours().size() > 7) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }
        for (var entry : request.openingHours().entrySet()) {
            if (!entry.getKey().matches("[1-7]") || entry.getValue() == null
                    || PharmacyHours.parse(entry.getValue().opensAt(), entry.getValue().closesAt()) == null) {
                throw new BusinessException(ErrorCode.INVALID_INPUT);
            }
        }
    }

    /** 확장자·MIME과 파일 시작 바이트를 확인해 위장 업로드를 거절한다. */
    private void validateFile(MultipartFile file) {
        if (file == null || file.isEmpty() || file.getSize() > MAX_FILE_BYTES) {
            throw new BusinessException(file != null && file.getSize() > MAX_FILE_BYTES
                    ? ErrorCode.UPLOAD_TOO_LARGE : ErrorCode.PARTNERSHIP_INVALID_FILE);
        }
        String name = file.getOriginalFilename() == null ? "" : file.getOriginalFilename().toLowerCase(Locale.ROOT);
        String type = file.getContentType() == null ? "" : file.getContentType().toLowerCase(Locale.ROOT);
        try (var input = file.getInputStream()) {
            byte[] header = input.readNBytes(8);
            boolean pdf = name.endsWith(".pdf") && type.equals("application/pdf")
                    && new String(header, StandardCharsets.US_ASCII).startsWith("%PDF-");
            boolean jpeg = (name.endsWith(".jpg") || name.endsWith(".jpeg")) && type.equals("image/jpeg")
                    && header.length > 2 && (header[0] & 0xff) == 0xff && (header[1] & 0xff) == 0xd8;
            boolean png = name.endsWith(".png") && type.equals("image/png") && header.length == 8
                    && (header[0] & 0xff) == 0x89 && header[1] == 'P' && header[2] == 'N' && header[3] == 'G';
            if (!pdf && !jpeg && !png) throw new BusinessException(ErrorCode.PARTNERSHIP_INVALID_FILE);
        } catch (IOException exception) {
            throw new BusinessException(ErrorCode.PARTNERSHIP_INVALID_FILE);
        }
    }

    /** DB 롤백 시 이미 저장한 두 서류를 정리한다. */
    private String storeForTransaction(MultipartFile file) {
        String key = storage.store(file, "partnership-documents").storageKey();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) storage.delete(key);
            }
        });
        return key;
    }

    /** DB 갱신이 확정된 후 교체된 구 서류를 지운다. */
    private void deleteAfterCommit(String storageKey) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() { storage.delete(storageKey); }
        });
    }

    /** 재신청 전에 잠가 둔 본인 신청과 기존 서류 키다. */
    private record RejectedApplication(long id, String status, String licenseKey, String registrationKey) { }

    private Application locked(long id) {
        List<String> states = jdbc.query("SELECT status FROM pharmacy_partnership_applications WHERE id = ? FOR UPDATE",
                (rs, row) -> rs.getString(1), id);
        if (states.isEmpty()) throw new BusinessException(ErrorCode.PARTNERSHIP_NOT_FOUND);
        if (!"PENDING".equals(states.getFirst())) throw new BusinessException(ErrorCode.PARTNERSHIP_INVALID_STATE);
        return find(id);
    }

    private Application find(long id) {
        List<Application> rows = jdbc.query("""
                SELECT id, applicant_user_id, external_code, pharmacy_name, pharmacy_address, pharmacy_phone,
                       opening_hours, owner_name, pharmacist_license_number, status, submitted_at, reviewed_at,
                       rejection_reason, pharmacist_license_storage_key, pharmacy_registration_storage_key
                FROM pharmacy_partnership_applications WHERE id = ?
                """, (rs, row) -> map(rs), id);
        if (rows.isEmpty()) throw new BusinessException(ErrorCode.PARTNERSHIP_NOT_FOUND);
        return rows.getFirst();
    }

    private Application map(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Application(rs.getLong("id"), rs.getLong("applicant_user_id"), rs.getString("external_code"),
                rs.getString("pharmacy_name"), rs.getString("pharmacy_address"), rs.getString("pharmacy_phone"),
                openingHours(rs.getString("opening_hours")), rs.getString("owner_name"), rs.getString("pharmacist_license_number"),
                rs.getString("status"), rs.getTimestamp("submitted_at").toLocalDateTime(),
                rs.getTimestamp("reviewed_at") == null ? null : rs.getTimestamp("reviewed_at").toLocalDateTime(),
                rs.getString("rejection_reason"), rs.getString("pharmacist_license_storage_key") != null,
                rs.getString("pharmacy_registration_storage_key") != null);
    }

    private long count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Long.class, args);
    }

    /** MySQL JSON 객체와 H2 테스트 DB가 문자열로 반환하는 JSON을 같은 구조로 읽는다. */
    @SuppressWarnings("unchecked")
    private Map<String, Object> openingHours(String stored) {
        Object value = json.readValue(stored, Object.class);
        if (value instanceof String encoded) value = json.readValue(encoded, Object.class);
        if (!(value instanceof Map<?, ?> map)) throw new BusinessException(ErrorCode.INTERNAL_SERVER_ERROR);
        return (Map<String, Object>) map;
    }

    private boolean tooLong(String value, int max) {
        return value == null || value.isBlank() || value.length() > max;
    }

    /** 신청 조회 응답에는 민감한 서류 저장 키를 포함하지 않는다. */
    public record Application(long id, long applicantUserId, String externalCode, String pharmacyName,
            String pharmacyAddress, String pharmacyPhone, Map<String, Object> openingHours, String ownerName,
            String pharmacistLicenseNumber, String status, LocalDateTime submittedAt,
            LocalDateTime reviewedAt, String rejectionReason, boolean hasPharmacistLicense,
            boolean hasPharmacyRegistration) { }

    /** 목록에는 서류 키와 면허번호를 포함하지 않는다. */
    public record ApplicationSummary(long id, String pharmacyName, String pharmacyAddress,
            String ownerName, String status, LocalDateTime submittedAt) { }

    /** 프론트의 페이지 탐색에 필요한 전체 개수와 페이지 수를 제공한다. */
    public record ApplicationPage(List<ApplicationSummary> content, int page, int size,
            long totalElements, long totalPages) { }
}
