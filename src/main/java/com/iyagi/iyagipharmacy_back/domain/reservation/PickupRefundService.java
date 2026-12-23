package com.iyagi.iyagipharmacy_back.domain.reservation;

import com.iyagi.iyagipharmacy_back.domain.reservation.PickupPaymentGateway.RefundResult;
import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import com.iyagi.iyagipharmacy_back.global.exception.ErrorCode;
import java.time.LocalDateTime;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
@EnableScheduling
class PickupRefundService {
    private static final String PAYMENT = """
            SELECT p.id, p.amount, p.transaction_key, p.refund_status, a.provider_transaction_id
            FROM payments p
            JOIN pickup_payment_attempts a ON a.reservation_id = p.reservation_id
                AND a.order_id = p.transaction_key AND a.amount = p.amount
            JOIN pickup_reservations r ON r.id = p.reservation_id
            WHERE p.status = 'PAID' AND a.status = 'PAID' AND a.provider = 'KAKAO_PAY'
                AND r.status IN ('REJECTED', 'CANCELLED')
            """;
    private final JdbcTemplate jdbc;
    private final PickupPaymentGateway gateway;

    PickupRefundService(JdbcTemplate jdbc, PickupPaymentGateway gateway) {
        this.jdbc = jdbc;
        this.gateway = gateway;
    }

    record Payment(long id, String tid, String orderId, int amount, String stage) { }

    private static final org.springframework.jdbc.core.RowMapper<Payment> MAPPER = (rs, row) ->
            new Payment(rs.getLong("id"), rs.getString("provider_transaction_id"),
                    rs.getString("transaction_key"), rs.getInt("amount"), rs.getString("refund_status"));

    static String publicStatus(String stage) {
        if (stage == null) return null;
        return switch (stage) {
            case "RETRY_1", "RETRY_2", "RETRY_3", "VERIFY" -> "PENDING";
            default -> stage;
        };
    }

    Payment prepare(long reservationId) {
        var rows = jdbc.query(PAYMENT + " AND p.reservation_id = ? FOR UPDATE", MAPPER, reservationId);
        if (rows.size() != 1) throw new BusinessException(ErrorCode.PAYMENT_VERIFICATION_FAILED);
        Payment payment = rows.getFirst();
        if (payment.amount() != PickupReservationService.DEPOSIT || payment.tid() == null || payment.tid().isBlank()
                || jdbc.update("UPDATE payments SET refund_status = 'PENDING' WHERE id = ? AND refund_status IS NULL",
                payment.id()) != 1)
            throw new BusinessException(ErrorCode.PAYMENT_VERIFICATION_FAILED);
        return payment;
    }

    void cancel(Payment payment) {
        RefundResult result = gateway.cancelKakao(payment.tid(), payment.orderId(), payment.amount());
        if (result == RefundResult.COMPLETED) {
            complete(payment);
        } else if (result == RefundResult.DENIED) {
            // A previous request may already have succeeded. Only verify from here on.
            jdbc.update("UPDATE payments SET refund_status = 'VERIFY' WHERE id = ? AND status = 'PAID'",
                    payment.id());
            reconcile(new Payment(payment.id(), payment.tid(), payment.orderId(), payment.amount(), "VERIFY"));
        }
    }

    // Leave enough time for the initial HTTP request. Persist each retry before sending it.
    @Scheduled(initialDelay = 60000, fixedDelay = 120000)
    void recover() {
        var pending = jdbc.query(PAYMENT + """
                 AND p.refund_status IN ('PENDING', 'RETRY_1', 'RETRY_2', 'RETRY_3', 'VERIFY')
                 AND r.closed_at < ? AND p.amount = ?
                """, MAPPER, LocalDateTime.now().minusMinutes(2), PickupReservationService.DEPOSIT);
        for (Payment payment : pending) reconcile(payment);
    }

    private void reconcile(Payment payment) {
        RefundResult result = gateway.lookupKakao(payment.tid(), payment.orderId(), payment.amount());
        if (result == RefundResult.COMPLETED) {
            complete(payment);
        } else if (result == RefundResult.AVAILABLE) {
            String next = switch (payment.stage()) {
                case "PENDING" -> "RETRY_1";
                case "RETRY_1" -> "RETRY_2";
                case "RETRY_2" -> "RETRY_3";
                default -> "FAILED";
            };
            int changed = jdbc.update("""
                    UPDATE payments SET refund_status = ?
                    WHERE id = ? AND status = 'PAID' AND refund_status = ?
                    """, next, payment.id(), payment.stage());
            if (changed == 1 && !"FAILED".equals(next)) cancel(payment);
        }
    }

    private void complete(Payment payment) {
        jdbc.update("""
                UPDATE payments SET status = 'REFUNDED', refund_status = 'COMPLETED',
                    refund_amount = amount, refunded_at = CURRENT_TIMESTAMP(6)
                WHERE id = ? AND status = 'PAID'
                """, payment.id());
    }
}
