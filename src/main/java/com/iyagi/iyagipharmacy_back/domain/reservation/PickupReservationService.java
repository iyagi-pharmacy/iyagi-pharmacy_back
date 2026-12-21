package com.iyagi.iyagipharmacy_back.domain.reservation;

import com.iyagi.iyagipharmacy_back.domain.user.entity.User;
import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import com.iyagi.iyagipharmacy_back.global.exception.ErrorCode;
import com.iyagi.iyagipharmacy_back.global.storage.FileStorageService;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.core.io.Resource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

@Service
public class PickupReservationService {
    public static final int DEPOSIT = 5000;
    private static final Set<String> LIST_STATUSES = Set.of(
            "PENDING_CONFIRMATION", "CONFIRMED", "COMPLETED", "CANCELLED", "REJECTED");
    private final JdbcTemplate jdbc;
    private final FileStorageService storage;
    private final PickupPaymentGateway gateway;
    private final String frontendUrl;
    private final TransactionTemplate transactions;
    private final PickupRefundService refunds;

    public PickupReservationService(JdbcTemplate jdbc, FileStorageService storage, PickupPaymentGateway gateway,
            TransactionTemplate transactions, PickupRefundService refunds,
            @Value("${app.payment.frontend-url:http://localhost:5173}") String frontendUrl) {
        this.jdbc = jdbc;
        this.storage = storage;
        this.gateway = gateway;
        this.transactions = transactions;
        this.refunds = refunds;
        this.frontendUrl = frontendUrl.replaceAll("/$", "");
    }

    @Transactional
    public Preparation prepare(User user, long pharmacyId, LocalDateTime pickupAt, String memo,
            Provider provider, MultipartFile prescription) {
        requirePickupApplicant(user, pharmacyId);
        if (provider != Provider.KAKAO_PAY) throw new BusinessException(ErrorCode.INVALID_INPUT);
        if (pickupAt == null || !pickupAt.isAfter(LocalDateTime.now()) || memo != null && memo.length() > 1000
                || prescription == null || prescription.isEmpty() || prescription.getSize() > 5L * 1024 * 1024
                || !List.of("application/pdf", "image/jpeg", "image/png").contains(prescription.getContentType()))
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        Integer approved = jdbc.queryForObject("SELECT COUNT(*) FROM pharmacies WHERE id = ? AND partnership_status = 'APPROVED'",
                Integer.class, pharmacyId);
        if (approved == null || approved == 0) throw new BusinessException(ErrorCode.PHARMACY_NOT_FOUND);
        String fileKey = storage.store(prescription, "prescriptions").storageKey();
        String originalName = safeFileName(prescription.getOriginalFilename());
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCompletion(int status) {
                if (status != STATUS_COMMITTED) storage.delete(fileKey);
            }
        });
        String orderId = UUID.randomUUID().toString();
        var key = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO pickup_payment_attempts
                    (consumer_id, pharmacy_id, pickup_at, request_memo, prescription_storage_key,
                     prescription_original_name, provider, order_id, amount, status)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, 5000, 'PREPARING')
                    """, new String[]{"id"});
            statement.setLong(1, user.getId());
            statement.setLong(2, pharmacyId);
            statement.setTimestamp(3, Timestamp.valueOf(pickupAt));
            statement.setString(4, memo);
            statement.setString(5, fileKey);
            statement.setString(6, originalName);
            statement.setString(7, provider.name());
            statement.setString(8, orderId);
            return statement;
        }, key);
        long id = key.getKey().longValue();
        String returnUrl = frontendUrl + "/pickup/payment/success?paymentAttemptId=" + id;
        var ready = gateway.readyKakao(orderId, user.getId(), returnUrl, returnUrl);
        jdbc.update("UPDATE pickup_payment_attempts SET provider_transaction_id = ?, status = 'READY' WHERE id = ?",
                ready.tid(), id);
        return new Preparation(id, provider, DEPOSIT, ready.redirectUrl());
    }

    @Transactional
    public Confirmation confirm(User user, long attemptId, String pgToken) {
        List<Attempt> attempts = jdbc.query("""
                SELECT consumer_id, pharmacy_id, pickup_at, request_memo, prescription_storage_key,
                       prescription_original_name,
                       provider, order_id, provider_transaction_id, status, reservation_id, amount
                FROM pickup_payment_attempts WHERE id = ? FOR UPDATE
                """, (rs, row) -> new Attempt(rs.getLong("consumer_id"), rs.getLong("pharmacy_id"),
                rs.getTimestamp("pickup_at").toLocalDateTime(), rs.getString("request_memo"),
                rs.getString("prescription_storage_key"), rs.getString("prescription_original_name"),
                Provider.valueOf(rs.getString("provider")),
                rs.getString("order_id"), rs.getString("provider_transaction_id"), rs.getString("status"),
                (Long) rs.getObject("reservation_id"), rs.getInt("amount")), attemptId);
        if (attempts.isEmpty()) throw new BusinessException(ErrorCode.PAYMENT_ATTEMPT_NOT_FOUND);
        Attempt attempt = attempts.getFirst();
        if (attempt.consumerId() != user.getId()) throw new BusinessException(ErrorCode.FORBIDDEN);
        if (attempt.reservationId() != null) {
            return jdbc.queryForObject("""
                    SELECT r.status, p.status AS payment_status
                    FROM pickup_reservations r JOIN payments p ON p.reservation_id = r.id
                    WHERE r.id = ? AND p.transaction_key = ?
                    """, (rs, row) -> new Confirmation(attempt.reservationId(), rs.getString("status"),
                    rs.getString("payment_status")), attempt.reservationId(), attempt.orderId());
        }
        if (!"READY".equals(attempt.status()) || attempt.amount() != DEPOSIT)
            throw new BusinessException(ErrorCode.PAYMENT_VERIFICATION_FAILED);
        if (attempt.provider() != Provider.KAKAO_PAY)
            throw new BusinessException(ErrorCode.PAYMENT_UNAVAILABLE);
        gateway.confirmKakao(attempt.transactionId(), attempt.orderId(), user.getId(), pgToken);
        var key = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO pickup_reservations
                    (consumer_id, pharmacy_id, pickup_at, status, prescription_storage_key,
                     prescription_original_name, request_memo)
                    VALUES (?, ?, ?, 'PENDING_CONFIRMATION', ?, ?, ?)
                    """, new String[]{"id"});
            statement.setLong(1, user.getId());
            statement.setLong(2, attempt.pharmacyId());
            statement.setTimestamp(3, Timestamp.valueOf(attempt.pickupAt()));
            statement.setString(4, attempt.fileKey());
            statement.setString(5, attempt.originalName());
            statement.setString(6, attempt.memo());
            return statement;
        }, key);
        long reservationId = key.getKey().longValue();
        jdbc.update("INSERT INTO payments (reservation_id, transaction_key, amount, status, paid_at) VALUES (?, ?, 5000, 'PAID', CURRENT_TIMESTAMP)",
                reservationId, attempt.orderId());
        jdbc.update("UPDATE pickup_payment_attempts SET status = 'PAID', reservation_id = ? WHERE id = ?",
                reservationId, attemptId);
        return new Confirmation(reservationId, "PENDING_CONFIRMATION", "PAID");
    }

    @Transactional
    public Preparation retry(User user, long attemptId) {
        List<Attempt> attempts = jdbc.query("""
                SELECT consumer_id, pharmacy_id, pickup_at, request_memo, prescription_storage_key,
                       prescription_original_name,
                       provider, order_id, provider_transaction_id, status, reservation_id, amount
                FROM pickup_payment_attempts WHERE id = ? FOR UPDATE
                """, (rs, row) -> new Attempt(rs.getLong("consumer_id"), rs.getLong("pharmacy_id"),
                rs.getTimestamp("pickup_at").toLocalDateTime(), rs.getString("request_memo"),
                rs.getString("prescription_storage_key"), rs.getString("prescription_original_name"),
                Provider.valueOf(rs.getString("provider")),
                rs.getString("order_id"), rs.getString("provider_transaction_id"), rs.getString("status"),
                (Long) rs.getObject("reservation_id"), rs.getInt("amount")), attemptId);
        if (attempts.isEmpty()) throw new BusinessException(ErrorCode.PAYMENT_ATTEMPT_NOT_FOUND);
        Attempt old = attempts.getFirst();
        if (old.consumerId() != user.getId()) throw new BusinessException(ErrorCode.FORBIDDEN);
        if (old.provider() != Provider.KAKAO_PAY) throw new BusinessException(ErrorCode.PAYMENT_UNAVAILABLE);
        requirePickupApplicant(user, old.pharmacyId());
        if (!"READY".equals(old.status()) || old.reservationId() != null
                || !old.pickupAt().isAfter(LocalDateTime.now()))
            throw new BusinessException(ErrorCode.PAYMENT_VERIFICATION_FAILED);
        Integer approved = jdbc.queryForObject("SELECT COUNT(*) FROM pharmacies WHERE id = ? AND partnership_status = 'APPROVED'",
                Integer.class, old.pharmacyId());
        if (approved == null || approved == 0) throw new BusinessException(ErrorCode.PHARMACY_NOT_FOUND);
        jdbc.update("UPDATE pickup_payment_attempts SET status = 'REPLACED' WHERE id = ?", attemptId);
        String orderId = UUID.randomUUID().toString();
        var key = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO pickup_payment_attempts
                    (consumer_id, pharmacy_id, pickup_at, request_memo, prescription_storage_key,
                     prescription_original_name, provider, order_id, amount, status)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, 5000, 'PREPARING')
                    """, new String[]{"id"});
            statement.setLong(1, user.getId());
            statement.setLong(2, old.pharmacyId());
            statement.setTimestamp(3, Timestamp.valueOf(old.pickupAt()));
            statement.setString(4, old.memo());
            statement.setString(5, old.fileKey());
            statement.setString(6, old.originalName());
            statement.setString(7, old.provider().name());
            statement.setString(8, orderId);
            return statement;
        }, key);
        long id = key.getKey().longValue();
        String returnUrl = frontendUrl + "/pickup/payment/success?paymentAttemptId=" + id;
        var ready = gateway.readyKakao(orderId, user.getId(), returnUrl, returnUrl);
        jdbc.update("UPDATE pickup_payment_attempts SET provider_transaction_id = ?, status = 'READY' WHERE id = ?",
                ready.tid(), id);
        return new Preparation(id, old.provider(), DEPOSIT, ready.redirectUrl());
    }

    static boolean isClosed(String status) {
        return "REJECTED".equals(status) || "CANCELLED".equals(status);
    }

    private static String cancelledBy(String status, Timestamp confirmedAt) {
        if (!"CANCELLED".equals(status)) return null;
        return confirmedAt == null ? "CONSUMER" : "PHARMACY_STAFF";
    }

    public record Cancelled(long reservationId, String status, String statusReason, String cancelledBy,
            OffsetDateTime closedAt, String paymentStatus, String refundStatus, Integer refundAmount,
            OffsetDateTime refundedAt) { }

    public Cancelled cancel(User user, long reservationId, String reason) {
        return cancel(user, reservationId, reason, false);
    }

    Cancelled cancelAsStaff(User staff, long reservationId, String reason) {
        return cancel(staff, reservationId, reason, true);
    }

    private record CancellationState(long consumerId, Long staffId, String status, String reason,
            String cancelledBy) { }

    private Cancelled cancel(User user, long reservationId, String reason, boolean asStaff) {
        String normalized = validateReason(reason);
        var payment = transactions.execute(tx -> {
            var rows = jdbc.query("""
                    SELECT r.consumer_id, p.staff_user_id, r.status, r.status_reason, r.confirmed_at
                    FROM pickup_reservations r JOIN pharmacies p ON p.id = r.pharmacy_id
                    WHERE r.id = ? FOR UPDATE
                    """, (rs, row) -> new CancellationState(rs.getLong("consumer_id"),
                    rs.getObject("staff_user_id", Long.class), rs.getString("status"), rs.getString("status_reason"),
                    cancelledBy(rs.getString("status"), rs.getTimestamp("confirmed_at"))), reservationId);
            if (rows.isEmpty()) throw new BusinessException(ErrorCode.RESERVATION_NOT_FOUND);
            var state = rows.getFirst();
            boolean allowed = asStaff
                    ? user.getRole() == User.Role.PHARMACY_STAFF && user.getId().equals(state.staffId())
                    : (user.getRole() == User.Role.CONSUMER || user.getRole() == User.Role.PHARMACY_STAFF)
                        && user.getId() == state.consumerId();
            if (!allowed) throw new BusinessException(ErrorCode.RESERVATION_ACCESS_DENIED);

            String actor = asStaff ? "PHARMACY_STAFF" : "CONSUMER";
            if (actor.equals(state.cancelledBy()) && normalized.equals(state.reason())) return null;
            String expected = asStaff ? "CONFIRMED" : "PENDING_CONFIRMATION";
            if (!expected.equals(state.status()))
                throw new BusinessException(ErrorCode.INVALID_RESERVATION_STATUS);
            jdbc.update("""
                    UPDATE pickup_reservations SET status = 'CANCELLED', status_reason = ?,
                        closed_at = CURRENT_TIMESTAMP(6) WHERE id = ?
                    """, normalized, reservationId);
            return refunds.prepare(reservationId);
        });
        if (payment != null) refunds.cancel(payment);
        var result = detailView(user, reservationId);
        return new Cancelled(reservationId, result.status(), result.statusReason(), result.cancelledBy(),
                result.closedAt(), result.paymentStatus(), result.refundStatus(), result.refundAmount(), result.refundedAt());
    }

    static String validateReason(String reason) {
        if (reason == null || reason.isBlank() || reason.codePointCount(0, reason.length()) > 500)
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        return reason.strip();
    }

    public List<Reservation> mine(User user) {
        if (user.getRole() == User.Role.CONSUMER) {
            return jdbc.query("""
                    SELECT id, consumer_id, pharmacy_id, pickup_at, status, request_memo
                    FROM pickup_reservations WHERE consumer_id = ? ORDER BY created_at DESC, id DESC
                    """, (rs, row) -> reservation(rs), user.getId());
        }
        if (user.getRole() == User.Role.PHARMACY_STAFF) {
            return jdbc.query("""
                    SELECT r.id, r.consumer_id, r.pharmacy_id, r.pickup_at, r.status, r.request_memo
                    FROM pickup_reservations r JOIN pharmacies p ON p.id = r.pharmacy_id
                    WHERE r.consumer_id = ? OR p.staff_user_id = ? ORDER BY r.created_at DESC, r.id DESC
                    """, (rs, row) -> reservation(rs), user.getId(), user.getId());
        }
        throw new BusinessException(ErrorCode.FORBIDDEN);
    }

    public ReservationPage consumerPage(User user, String status, int page, int size) {
        if (user.getRole() != User.Role.CONSUMER && user.getRole() != User.Role.PHARMACY_STAFF)
            throw new BusinessException(ErrorCode.RESERVATION_ACCESS_DENIED);
        validatePage(status, page, size);
        String filter = status == null || status.isBlank() ? "" : " AND r.status = ?";
        Object[] countArgs = filter.isEmpty() ? new Object[]{user.getId()} : new Object[]{user.getId(), status};
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM pickup_reservations r WHERE r.consumer_id = ?" + filter,
                Long.class, countArgs);
        Object[] contentArgs = filter.isEmpty()
                ? new Object[]{user.getId(), size, page * size} : new Object[]{user.getId(), status, size, page * size};
        List<ReservationListItem> content = jdbc.query("""
                SELECT r.id, r.pharmacy_id, p.name AS pharmacy_name, r.pickup_at, r.status,
                       r.prescription_storage_key, r.prescription_original_name, r.request_memo, r.created_at,
                       pay.amount AS payment_amount, pay.status AS payment_status, r.additional_payment_amount,
                       r.confirmed_at, r.status_reason, r.closed_at, pay.refund_status, pay.refund_amount, pay.refunded_at
                FROM pickup_reservations r JOIN pharmacies p ON p.id = r.pharmacy_id
                LEFT JOIN payments pay ON pay.id = (
                    SELECT latest.id FROM payments latest WHERE latest.reservation_id = r.id
                    ORDER BY latest.id DESC LIMIT 1)
                WHERE r.consumer_id = ?
                """ + filter + " ORDER BY r.created_at DESC, r.id DESC LIMIT ? OFFSET ?",
                (rs, row) -> listItem(rs, false), contentArgs);
        long count = total == null ? 0 : total;
        return new ReservationPage(content, page, size, count, (count + size - 1) / size);
    }

    public ReservationPage staffPage(User user, String status, int page, int size) {
        requireStaff(user);
        validatePage(status, page, size);
        String filter = status == null || status.isBlank() ? "" : " AND r.status = ?";
        Object[] countArgs = filter.isEmpty() ? new Object[]{user.getId()} : new Object[]{user.getId(), status};
        Long total = jdbc.queryForObject("""
                SELECT COUNT(*) FROM pickup_reservations r JOIN pharmacies p ON p.id = r.pharmacy_id
                WHERE p.staff_user_id = ?
                """ + filter, Long.class, countArgs);
        Object[] contentArgs = filter.isEmpty()
                ? new Object[]{user.getId(), size, page * size} : new Object[]{user.getId(), status, size, page * size};
        List<ReservationListItem> content = jdbc.query("""
                SELECT r.id, r.pharmacy_id, p.name AS pharmacy_name, r.consumer_id,
                       u.full_name AS consumer_name, r.pickup_at, r.status,
                       r.prescription_storage_key, r.prescription_original_name, r.request_memo, r.created_at,
                       pay.amount AS payment_amount, pay.status AS payment_status, r.additional_payment_amount,
                       r.confirmed_at, r.status_reason, r.closed_at, pay.refund_status, pay.refund_amount, pay.refunded_at
                FROM pickup_reservations r JOIN pharmacies p ON p.id = r.pharmacy_id
                JOIN users u ON u.id = r.consumer_id
                LEFT JOIN payments pay ON pay.id = (
                    SELECT latest.id FROM payments latest WHERE latest.reservation_id = r.id
                    ORDER BY latest.id DESC LIMIT 1)
                WHERE p.staff_user_id = ?
                """ + filter + " ORDER BY r.created_at DESC, r.id DESC LIMIT ? OFFSET ?",
                (rs, row) -> listItem(rs, true), contentArgs);
        long count = total == null ? 0 : total;
        return new ReservationPage(content, page, size, count, (count + size - 1) / size);
    }

    public ActiveReservation active(User user) {
        if (user.getRole() != User.Role.CONSUMER && user.getRole() != User.Role.PHARMACY_STAFF)
            throw new BusinessException(ErrorCode.RESERVATION_ACCESS_DENIED);
        List<ActiveReservation> found = jdbc.query("""
                SELECT r.id, r.pharmacy_id, p.name AS pharmacy_name, r.pickup_at, r.status,
                       pay.status AS payment_status
                FROM pickup_reservations r JOIN pharmacies p ON p.id = r.pharmacy_id
                LEFT JOIN payments pay ON pay.id = (
                    SELECT latest.id FROM payments latest WHERE latest.reservation_id = r.id
                    ORDER BY latest.id DESC LIMIT 1)
                WHERE r.consumer_id = ? AND r.status IN ('PENDING_CONFIRMATION', 'CONFIRMED')
                ORDER BY ABS(TIMESTAMPDIFF(SECOND, CURRENT_TIMESTAMP, r.pickup_at)),
                         r.created_at DESC, r.id DESC LIMIT 1
                """, (rs, row) -> new ActiveReservation(rs.getLong("id"), reservationNumber(rs.getLong("id")),
                rs.getLong("pharmacy_id"), rs.getString("pharmacy_name"), atSeoul(rs.getTimestamp("pickup_at")),
                rs.getString("status"), rs.getString("payment_status")), user.getId());
        return found.isEmpty() ? null : found.getFirst();
    }

    private void validatePage(String status, int page, int size) {
        if (page < 0 || size < 1 || size > 100 || (long) page * size > Integer.MAX_VALUE
                || status != null && !status.isBlank() && !LIST_STATUSES.contains(status))
            throw new BusinessException(ErrorCode.INVALID_INPUT);
    }

    private ReservationListItem listItem(java.sql.ResultSet rs, boolean staff) throws java.sql.SQLException {
        return new ReservationListItem(rs.getLong("id"), reservationNumber(rs.getLong("id")),
                staff ? null : rs.getLong("pharmacy_id"), staff ? null : rs.getString("pharmacy_name"),
                staff ? rs.getLong("consumer_id") : null, staff ? rs.getString("consumer_name") : null,
                atSeoul(rs.getTimestamp("pickup_at")), rs.getString("status"),
                staff && isClosed(rs.getString("status")) ? null : prescriptionFileName(rs.getString("prescription_storage_key"),
                        rs.getString("prescription_original_name")), rs.getString("request_memo"),
                rs.getObject("payment_amount") == null ? null : rs.getInt("payment_amount"),
                rs.getString("payment_status"),
                atSeoul(rs.getTimestamp("created_at")), rs.getString("status_reason"),
                atSeoul(rs.getTimestamp("closed_at")), PickupRefundService.publicStatus(rs.getString("refund_status")),
                rs.getObject("refund_amount", Integer.class), atSeoul(rs.getTimestamp("refunded_at")),
                cancelledBy(rs.getString("status"), rs.getTimestamp("confirmed_at")), additionalPaymentAmount(rs));
    }

    private Integer additionalPaymentAmount(java.sql.ResultSet rs) throws java.sql.SQLException {
        return "COMPLETED".equals(rs.getString("status"))
                ? rs.getObject("additional_payment_amount", Integer.class) : null;
    }

    private String reservationNumber(long id) { return "DL-%04d".formatted(id); }

    private void requireStaff(User user) {
        if (user.getRole() != User.Role.PHARMACY_STAFF)
            throw new BusinessException(ErrorCode.RESERVATION_ACCESS_DENIED);
    }

    public Reservation detail(User user, long reservationId) {
        List<Reservation> rows = jdbc.query("""
                SELECT id, consumer_id, pharmacy_id, pickup_at, status, request_memo
                FROM pickup_reservations WHERE id = ?
                """, (rs, row) -> reservation(rs), reservationId);
        if (rows.isEmpty()) throw new BusinessException(ErrorCode.RESERVATION_NOT_FOUND);
        Reservation row = rows.getFirst();
        if ((user.getRole() == User.Role.CONSUMER || user.getRole() == User.Role.PHARMACY_STAFF)
                && row.consumerId() == user.getId()) return row;
        if (user.getRole() == User.Role.PHARMACY_STAFF) {
            Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM pharmacies WHERE id = ? AND staff_user_id = ?",
                    Integer.class, row.pharmacyId(), user.getId());
            if (count != null && count > 0) return row;
        }
        throw new BusinessException(ErrorCode.RESERVATION_ACCESS_DENIED);
    }

    public ReservationDetail detailView(User user, long reservationId) {
        detail(user, reservationId);
        return jdbc.queryForObject("""
                SELECT r.id, r.status, r.pickup_at, r.prescription_storage_key,
                       r.prescription_original_name, r.request_memo,
                       r.confirmed_at, r.completed_at, r.created_at, r.additional_payment_amount,
                       p.id AS pharmacy_id, p.name AS pharmacy_name, p.address AS pharmacy_address,
                       p.phone AS pharmacy_phone, u.id AS consumer_id, u.full_name AS consumer_name,
                       pay.id AS payment_id, pay.amount AS payment_amount, pay.status AS payment_status,
                       r.status_reason, r.closed_at, pay.refund_status, pay.refund_amount, pay.refunded_at,
                       pay.paid_at AS payment_paid_at, attempt.provider AS payment_provider
                FROM pickup_reservations r
                JOIN pharmacies p ON p.id = r.pharmacy_id
                JOIN users u ON u.id = r.consumer_id
                LEFT JOIN payments pay ON pay.id = (
                    SELECT latest.id FROM payments latest WHERE latest.reservation_id = r.id
                    ORDER BY latest.id DESC LIMIT 1)
                LEFT JOIN pickup_payment_attempts attempt ON attempt.reservation_id = r.id
                WHERE r.id = ?
                """, (rs, row) -> new ReservationDetail(
                rs.getLong("id"), "DL-%04d".formatted(rs.getLong("id")), rs.getString("status"),
                new PharmacyInfo(rs.getLong("pharmacy_id"), rs.getString("pharmacy_name"),
                        rs.getString("pharmacy_address"), rs.getString("pharmacy_phone")),
                new ConsumerInfo(rs.getLong("consumer_id"), rs.getString("consumer_name")),
                atSeoul(rs.getTimestamp("pickup_at")),
                isClosed(rs.getString("status")) && rs.getLong("consumer_id") != user.getId()
                        ? null : new PrescriptionInfo(prescriptionFileName(rs.getString("prescription_storage_key"),
                        rs.getString("prescription_original_name"))),
                rs.getString("request_memo"),
                rs.getObject("payment_id") == null ? null : new PaymentInfo(
                        rs.getLong("payment_id"), rs.getString("payment_provider"),
                        rs.getInt("payment_amount"), rs.getString("payment_status"),
                        atSeoul(rs.getTimestamp("payment_paid_at"))),
                atSeoul(rs.getTimestamp("confirmed_at")), atSeoul(rs.getTimestamp("completed_at")),
                atSeoul(rs.getTimestamp("created_at")), rs.getString("status_reason"),
                atSeoul(rs.getTimestamp("closed_at")), PickupRefundService.publicStatus(rs.getString("refund_status")),
                rs.getObject("refund_amount", Integer.class), atSeoul(rs.getTimestamp("refunded_at")),
                rs.getString("payment_status"), cancelledBy(rs.getString("status"), rs.getTimestamp("confirmed_at")),
                additionalPaymentAmount(rs)), reservationId);
    }

    private OffsetDateTime atSeoul(Timestamp value) {
        return value == null ? null : value.toLocalDateTime().atOffset(ZoneOffset.ofHours(9));
    }

    private String prescriptionFileName(String storageKey, String originalName) {
        if (originalName != null && !originalName.isBlank()) return originalName;
        String suffix = storageKey != null && storageKey.toLowerCase().matches(".*\\.(pdf|png|jpg)$")
                ? storageKey.substring(storageKey.lastIndexOf('.')).toLowerCase() : "";
        return "prescription" + suffix;
    }

    private String safeFileName(String original) {
        if (original == null || original.isBlank()) return "prescription";
        String name = original.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1).replaceAll("[\\r\\n\\p{Cntrl}]", "").strip();
        return name.isBlank() ? "prescription" : name.substring(0, Math.min(name.length(), 255));
    }

    public Resource prescription(User user, long reservationId) {
        Reservation reservation = detail(user, reservationId);
        if (isClosed(reservation.status()) && reservation.consumerId() != user.getId())
            throw new BusinessException(ErrorCode.RESERVATION_ACCESS_DENIED);
        String key = jdbc.queryForObject("SELECT prescription_storage_key FROM pickup_reservations WHERE id = ?",
                String.class, reservationId);
        return storage.load(key);
    }

    private Reservation reservation(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Reservation(rs.getLong("id"), rs.getLong("consumer_id"), rs.getLong("pharmacy_id"),
                rs.getTimestamp("pickup_at").toLocalDateTime(), rs.getString("status"), rs.getString("request_memo"));
    }

    private void requirePickupApplicant(User user, long pharmacyId) {
        if (user.getRole() != User.Role.CONSUMER && user.getRole() != User.Role.PHARMACY_STAFF)
            throw new BusinessException(ErrorCode.FORBIDDEN);
        if (user.getRole() == User.Role.PHARMACY_STAFF) {
            Integer own = jdbc.queryForObject("SELECT COUNT(*) FROM pharmacies WHERE id = ? AND staff_user_id = ?",
                    Integer.class, pharmacyId, user.getId());
            if (own != null && own > 0) throw new BusinessException(ErrorCode.FORBIDDEN);
        }
    }

    public enum Provider { KAKAO_PAY, NAVER_PAY }
    public record Preparation(long paymentAttemptId, Provider paymentProvider, int amount, String redirectUrl) { }
    public record Confirmation(long reservationId, String status, String paymentStatus) { }
    public record Reservation(long id, long consumerId, long pharmacyId, LocalDateTime pickupAt,
            String status, String requestMemo) { }
    public record ReservationDetail(long reservationId, String reservationNumber, String status,
            PharmacyInfo pharmacy, ConsumerInfo consumer, OffsetDateTime pickupAt,
            PrescriptionInfo prescription, String requestMemo, PaymentInfo payment,
            OffsetDateTime confirmedAt, OffsetDateTime completedAt, OffsetDateTime createdAt,
            String statusReason, OffsetDateTime closedAt, String refundStatus, Integer refundAmount,
            OffsetDateTime refundedAt, String paymentStatus, String cancelledBy, Integer additionalPaymentAmount) { }
    public record PharmacyInfo(long pharmacyId, String name, String address, String phone) { }
    public record ConsumerInfo(long consumerId, String name) { }
    public record PrescriptionInfo(String fileName) { }
    public record PaymentInfo(long paymentId, String provider, int amount, String status, OffsetDateTime paidAt) { }
    public record ReservationPage(List<ReservationListItem> content, int page, int size,
            long totalElements, long totalPages) { }
    public record ReservationListItem(long reservationId, String reservationNumber,
            Long pharmacyId, String pharmacyName, Long consumerId, String consumerName,
            OffsetDateTime pickupAt, String status, String prescriptionFileName, String requestMemo,
            Integer paymentAmount, String paymentStatus, OffsetDateTime createdAt,
            String statusReason, OffsetDateTime closedAt, String refundStatus, Integer refundAmount,
            OffsetDateTime refundedAt, String cancelledBy, Integer additionalPaymentAmount) { }
    public record ActiveReservation(long reservationId, String reservationNumber, long pharmacyId,
            String pharmacyName, OffsetDateTime pickupAt, String status, String paymentStatus) { }
    private record Attempt(long consumerId, long pharmacyId, LocalDateTime pickupAt, String memo, String fileKey,
            String originalName,
            Provider provider, String orderId, String transactionId, String status, Long reservationId, int amount) { }
}
