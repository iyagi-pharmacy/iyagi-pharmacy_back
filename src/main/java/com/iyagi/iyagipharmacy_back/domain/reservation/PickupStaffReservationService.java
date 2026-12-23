package com.iyagi.iyagipharmacy_back.domain.reservation;

import com.iyagi.iyagipharmacy_back.domain.user.entity.User;
import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import com.iyagi.iyagipharmacy_back.global.exception.ErrorCode;
import com.iyagi.iyagipharmacy_back.global.storage.FileStorageService;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.core.io.Resource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class PickupStaffReservationService {
    private final JdbcTemplate jdbc;
    private final PickupReservationService reservations;
    private final FileStorageService storage;

    private final TransactionTemplate transactions;
    private final PickupRefundService refunds;
    private final ApplicationEventPublisher events;

    public PickupStaffReservationService(JdbcTemplate jdbc, PickupReservationService reservations,
            FileStorageService storage, TransactionTemplate transactions, PickupRefundService refunds,
            ApplicationEventPublisher events) {
        this.events = events;
        this.transactions = transactions;
        this.refunds = refunds;
        this.jdbc = jdbc;
        this.reservations = reservations;
        this.storage = storage;
    }

    public PickupReservationService.ReservationPage list(User staff, String status, int page, int size) {
        return reservations.staffPage(staff, status, page, size);
    }

    public StaffDetail detail(User staff, long reservationId) {
        requireAssigned(staff, reservationId, false);
        var detail = reservations.detailView(staff, reservationId);
        String phone = jdbc.queryForObject("SELECT phone_number FROM users WHERE id = ?",
                String.class, detail.consumer().consumerId());
        return new StaffDetail(detail.reservationId(), detail.reservationNumber(), detail.status(),
                new StaffConsumer(detail.consumer().consumerId(), detail.consumer().name(), phone),
                detail.pharmacy(), detail.pickupAt(), detail.prescription(), detail.requestMemo(),
                detail.payment(), detail.confirmedAt(), detail.completedAt(), detail.createdAt(),
                detail.statusReason(), detail.closedAt(), detail.paymentStatus(), detail.refundStatus(),
                detail.refundAmount(), detail.refundedAt(), detail.cancelledBy(), detail.additionalPaymentAmount());
    }

    public PrescriptionDownload prescription(User staff, long reservationId) {
        if (PickupReservationService.isClosed(requireAssigned(staff, reservationId, false).status()))
            throw new BusinessException(ErrorCode.RESERVATION_ACCESS_DENIED);
        List<PrescriptionInfo> files = jdbc.query("""
                SELECT prescription_storage_key, prescription_original_name
                FROM pickup_reservations WHERE id = ?
                """, (rs, row) -> new PrescriptionInfo(rs.getString(1), rs.getString(2)), reservationId);
        PrescriptionInfo file = files.getFirst();
        String name = file.originalName() == null || file.originalName().isBlank()
                ? "prescription" + extension(file.storageKey()) : file.originalName();
        String mediaType = switch (extension(file.storageKey())) {
            case ".pdf" -> "application/pdf";
            case ".png" -> "image/png";
            case ".jpg" -> "image/jpeg";
            default -> "application/octet-stream";
        };
        return new PrescriptionDownload(storage.load(file.storageKey()), name, mediaType);
    }

    public PickupReservationService.Cancelled cancel(User staff, long reservationId, String reason) {
        return reservations.cancelAsStaff(staff, reservationId, reason);
    }

    public record Rejected(long reservationId, String status, String statusReason, OffsetDateTime closedAt,
            String paymentStatus, String refundStatus, Integer refundAmount, OffsetDateTime refundedAt) { }

    public Rejected reject(User staff, long reservationId, String reason) {
        String normalized = PickupReservationService.validateReason(reason);
        var payment = transactions.execute(tx -> {
            var state = requireAssigned(staff, reservationId, true);
            if ("REJECTED".equals(state.status()) && normalized.equals(jdbc.queryForObject(
                    "SELECT status_reason FROM pickup_reservations WHERE id = ?", String.class, reservationId)))
                return null;
            if (!"PENDING_CONFIRMATION".equals(state.status()))
                throw new BusinessException(ErrorCode.INVALID_RESERVATION_STATUS);
            jdbc.update("""
                    UPDATE pickup_reservations SET status = 'REJECTED', status_reason = ?,
                        closed_at = CURRENT_TIMESTAMP(6) WHERE id = ?
                    """, normalized, reservationId);
            return refunds.prepare(reservationId);
        });
        // Commit the rejection before contacting Kakao. Replayed requests only read the result.
        if (payment != null) refunds.cancel(payment);
        var result = detail(staff, reservationId);
        return new Rejected(reservationId, result.status(), result.statusReason(), result.closedAt(),
                result.paymentStatus(), result.refundStatus(), result.refundAmount(), result.refundedAt());
    }

    @Transactional
    public Confirmed confirm(User staff, long reservationId) {
        ReservationState state = requireAssigned(staff, reservationId, true);
        if ("CONFIRMED".equals(state.status())) {
            Long roomId = jdbc.queryForObject("SELECT id FROM pickup_chat_rooms WHERE reservation_id = ?",
                    Long.class, reservationId);
            Timestamp confirmedAt = jdbc.queryForObject("SELECT confirmed_at FROM pickup_reservations WHERE id = ?",
                    Timestamp.class, reservationId);
            return new Confirmed(reservationId, "CONFIRMED", atSeoul(confirmedAt), roomId);
        }
        if (!"PENDING_CONFIRMATION".equals(state.status()))
            throw new BusinessException(ErrorCode.INVALID_RESERVATION_STATUS);
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("UPDATE pickup_reservations SET status = 'CONFIRMED', confirmed_at = ? WHERE id = ?",
                Timestamp.valueOf(now), reservationId);
        jdbc.update("INSERT INTO pickup_chat_rooms (reservation_id) VALUES (?)", reservationId);
        Long roomId = jdbc.queryForObject("SELECT id FROM pickup_chat_rooms WHERE reservation_id = ?",
                Long.class, reservationId);
        return new Confirmed(reservationId, "CONFIRMED", now.atOffset(ZoneOffset.ofHours(9)), roomId);
    }

    @Transactional
    public UpdatedRequestMemo updateRequestMemo(User staff, long reservationId, String requestMemo) {
        if (requestMemo != null && requestMemo.length() > 1000)
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        var state = requireAssigned(staff, reservationId, true);
        if (!"CONFIRMED".equals(state.status()))
            throw new BusinessException(ErrorCode.INVALID_RESERVATION_STATUS);
        jdbc.update("UPDATE pickup_reservations SET request_memo = ? WHERE id = ?", requestMemo, reservationId);
        jdbc.query("SELECT id FROM pickup_chat_rooms WHERE reservation_id = ?",
                (rs, row) -> rs.getLong("id"), reservationId).stream().findFirst()
                .ifPresent(roomId -> events.publishEvent(new RequestMemoChanged(roomId, reservationId)));
        return new UpdatedRequestMemo(reservationId, requestMemo);
    }

    public record RequestMemoChanged(long roomId, long reservationId) { }

    public record UpdatedRequestMemo(long reservationId, String requestMemo) { }

    @Transactional
    public Completed complete(User staff, long reservationId, int additionalPaymentAmount) {
        if (additionalPaymentAmount < 0)
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        ReservationState state = requireAssigned(staff, reservationId, true);
        if ("COMPLETED".equals(state.status())) {
            var values = jdbc.queryForMap("""
                    SELECT additional_payment_amount, completed_at FROM pickup_reservations WHERE id = ?
                    """, reservationId);
            return new Completed(reservationId, "COMPLETED",
                    ((Number) values.get("additional_payment_amount")).intValue(),
                    atSeoul((Timestamp) values.get("completed_at")));
        }
        if (!"CONFIRMED".equals(state.status()))
            throw new BusinessException(ErrorCode.INVALID_RESERVATION_STATUS);
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("""
                UPDATE pickup_reservations SET status = 'COMPLETED', completed_at = ?,
                       additional_payment_amount = ? WHERE id = ?
                """, Timestamp.valueOf(now), additionalPaymentAmount, reservationId);
        return new Completed(reservationId, "COMPLETED", additionalPaymentAmount,
                now.atOffset(ZoneOffset.ofHours(9)));
    }

    private ReservationState requireAssigned(User staff, long reservationId, boolean lock) {
        if (staff.getRole() != User.Role.PHARMACY_STAFF)
            throw new BusinessException(ErrorCode.RESERVATION_ACCESS_DENIED);
        List<ReservationState> found = jdbc.query("""
                SELECT r.status, p.staff_user_id FROM pickup_reservations r
                JOIN pharmacies p ON p.id = r.pharmacy_id WHERE r.id = ?
                """ + (lock ? " FOR UPDATE" : ""),
                (rs, row) -> new ReservationState(rs.getString("status"),
                        rs.getObject("staff_user_id") == null ? null : rs.getLong("staff_user_id")), reservationId);
        if (found.isEmpty()) throw new BusinessException(ErrorCode.RESERVATION_NOT_FOUND);
        ReservationState state = found.getFirst();
        if (state.staffUserId() == null || !state.staffUserId().equals(staff.getId()))
            throw new BusinessException(ErrorCode.RESERVATION_ACCESS_DENIED);
        return state;
    }

    private OffsetDateTime atSeoul(Timestamp value) {
        return value == null ? null : value.toLocalDateTime().atOffset(ZoneOffset.ofHours(9));
    }

    private String extension(String storageKey) {
        int index = storageKey.lastIndexOf('.');
        return index < 0 ? "" : storageKey.substring(index).toLowerCase();
    }

    private record ReservationState(String status, Long staffUserId) { }
    private record PrescriptionInfo(String storageKey, String originalName) { }
    public record StaffConsumer(long consumerId, String name, String phone) { }
    public record StaffDetail(long reservationId, String reservationNumber, String status,
            StaffConsumer consumer, PickupReservationService.PharmacyInfo pharmacy,
            OffsetDateTime pickupAt, PickupReservationService.PrescriptionInfo prescription,
            String requestMemo, PickupReservationService.PaymentInfo payment,
            OffsetDateTime confirmedAt, OffsetDateTime completedAt, OffsetDateTime createdAt,
            String statusReason, OffsetDateTime closedAt, String paymentStatus, String refundStatus,
            Integer refundAmount, OffsetDateTime refundedAt, String cancelledBy, Integer additionalPaymentAmount) { }
    public record PrescriptionDownload(Resource resource, String fileName, String mediaType) { }
    public record Confirmed(long reservationId, String status, OffsetDateTime confirmedAt, long chatRoomId) { }
    public record Completed(long reservationId, String status, int additionalPaymentAmount,
            OffsetDateTime completedAt) { }
}
