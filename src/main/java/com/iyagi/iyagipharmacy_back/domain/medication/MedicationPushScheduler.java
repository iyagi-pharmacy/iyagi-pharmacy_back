package com.iyagi.iyagipharmacy_back.domain.medication;

import com.iyagi.iyagipharmacy_back.domain.medication.MedicationPushGateway.Payload;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class MedicationPushScheduler {
    private static final int BATCH_SIZE = 20;
    private static final int MAX_ATTEMPTS = 3;
    private static final Duration MAX_DELAY = Duration.ofMinutes(15);
    private static final String DOSE = MedicationReminderService.DOSE;

    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final MedicationPushGateway gateway;
    private final MedicationPushSubscriptionService subscriptions;

    public MedicationPushScheduler(JdbcClient jdbc, TransactionTemplate transactions, MedicationPushGateway gateway,
            MedicationPushSubscriptionService subscriptions) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.gateway = gateway;
        this.subscriptions = subscriptions;
    }

    @Scheduled(initialDelay = 30000, fixedDelay = 30000)
    void tick() {
        if (gateway.configured()) process(Instant.now());
    }

    void process(Instant now) {
        var due = jdbc.sql("""
                SELECT id, medication_id FROM medication_reminders
                WHERE reminder_type = :type AND is_active = TRUE AND next_fire_at <= :now
                ORDER BY next_fire_at, id LIMIT :limit
                """).param("type", DOSE).param("now", utc(now)).param("limit", BATCH_SIZE)
                .query((rs, row) -> new DueReminder(rs.getLong("id"), rs.getLong("medication_id"))).list();
        for (var reminder : due) {
            transactions.executeWithoutResult(tx -> enqueue(reminder, now));
        }

        var pending = jdbc.sql("""
                SELECT d.id, r.medication_id
                FROM medication_push_deliveries d JOIN medication_reminders r ON r.id = d.reminder_id
                WHERE d.status = 'PENDING' AND d.next_attempt_at <= :now
                ORDER BY d.next_attempt_at, d.id LIMIT :limit
                """).param("now", utc(now)).param("limit", BATCH_SIZE)
                .query((rs, row) -> new PendingDelivery(rs.getLong("id"), rs.getLong("medication_id"))).list();
        for (var delivery : pending) {
            transactions.executeWithoutResult(tx -> dispatch(delivery, now));
        }
    }

    private void enqueue(DueReminder due, Instant now) {
        var medication = lockMedication(due.medicationId());
        var reminder = lockReminder(due.id());
        if (reminder == null || !reminder.active() || reminder.nextFireAt() == null
                || reminder.nextFireAt().isAfter(now)) return;

        Instant next = null;
        if (!medication.deleted()) {
            Instant scheduledAt = reminder.nextFireAt();
            if (eligible(medication, reminder, scheduledAt, now)) {
                // 예정 시각 저장과 다음 시각 갱신은 같은 트랜잭션에서 처리한다.
                jdbc.sql("""
                        INSERT INTO medication_push_deliveries
                            (reminder_id, subscription_id, subscription_version, scheduled_at, status, next_attempt_at)
                        SELECT :reminderId, s.id, s.subscription_version, :scheduledAt, 'PENDING', :now
                        FROM web_push_subscriptions s
                        WHERE s.user_id = :ownerId AND s.is_active = TRUE
                          AND NOT EXISTS (
                              SELECT 1 FROM medication_dose_records
                              WHERE reminder_id = :reminderId AND scheduled_at = :scheduledAt
                          )
                        ON DUPLICATE KEY UPDATE scheduled_at = medication_push_deliveries.scheduled_at
                        """).param("reminderId", due.id()).param("scheduledAt", utc(scheduledAt))
                        .param("now", utc(now)).param("ownerId", medication.ownerId()).update();
            }
            next = MedicationReminderService.nextTriggerAt(now, medication.startedOn(), medication.endedOn(),
                    reminder.time(), reminder.zone(), reminder.weekdaysMask());
        }
        jdbc.sql("UPDATE medication_reminders SET next_fire_at = :next WHERE id = :id")
                .param("id", due.id()).param("next", utc(next)).update();
    }

    private void dispatch(PendingDelivery pending, Instant now) {
        // 등록과 수정에서 사용하는 복용약 → 알림 순서로 잠근다.
        var medication = lockMedication(pending.medicationId());
        var delivery = jdbc.sql("""
                SELECT reminder_id, subscription_id, subscription_version, scheduled_at, attempt_count
                FROM medication_push_deliveries
                WHERE id = :id AND status = 'PENDING' AND next_attempt_at <= :now FOR UPDATE
                """).param("id", pending.id()).param("now", utc(now))
                .query((rs, row) -> new Delivery(rs.getLong("reminder_id"), rs.getLong("subscription_id"),
                        rs.getLong("subscription_version"), rs.getObject("scheduled_at", LocalDateTime.class)
                                .toInstant(ZoneOffset.UTC), rs.getInt("attempt_count")))
                .optional().orElse(null);
        if (delivery == null) return;
        var reminder = lockReminder(delivery.reminderId());
        if (medication.deleted() || reminder == null || !reminder.active()
                || !eligible(medication, reminder, delivery.scheduledAt(), now)) {
            finish(pending.id(), "SKIPPED", delivery.attempts(), null, null);
            return;
        }
        var recipient = jdbc.sql("""
                SELECT endpoint, p256dh, auth FROM web_push_subscriptions
                WHERE id = :id AND user_id = :ownerId AND subscription_version = :version AND is_active = TRUE
                FOR UPDATE
                """).param("id", delivery.subscriptionId()).param("ownerId", medication.ownerId())
                .param("version", delivery.subscriptionVersion())
                .query((rs, row) -> new Recipient(rs.getString("endpoint"), rs.getString("p256dh"), rs.getString("auth")))
                .optional().orElse(null);
        if (recipient == null) {
            finish(pending.id(), "SKIPPED", delivery.attempts(), null, null);
            return;
        }

        // 완료 기록을 남길 때까지 잠금을 유지해 다른 서버의 동일 발송과 구독 계정 전환을 직렬화한다.
        var payload = new Payload("복약 시간이에요", "등록한 복약 일정을 확인해 주세요.",
                "/medications/" + pending.medicationId());
        var result = gateway.send(recipient.endpoint(), recipient.p256dh(), recipient.auth(), payload);
        int attempts = delivery.attempts() + 1;
        switch (result) {
            case ACCEPTED -> finish(pending.id(), "SENT", attempts, null, now);
            case EXPIRED -> {
                subscriptions.deactivate(delivery.subscriptionId());
                finish(pending.id(), "SKIPPED", attempts, null, null);
            }
            case REJECTED -> finish(pending.id(), "FAILED", attempts, null, null);
            case RETRYABLE -> {
                Instant retryAt = now.plus(Duration.ofMinutes(attempts));
                if (attempts >= MAX_ATTEMPTS || !eligible(medication, reminder, delivery.scheduledAt(), retryAt)) {
                    finish(pending.id(), "FAILED", attempts, null, null);
                } else {
                    finish(pending.id(), "PENDING", attempts, retryAt, null);
                }
            }
        }
    }

    private boolean eligible(Medication medication, Schedule reminder, Instant scheduledAt, Instant now) {
        if (scheduledAt.plus(MAX_DELAY).isBefore(now)) return false;
        LocalDate dueDay = scheduledAt.atZone(reminder.zone()).toLocalDate();
        LocalDate today = now.atZone(reminder.zone()).toLocalDate();
        return !dueDay.isBefore(medication.startedOn())
                && (medication.endedOn() == null || !today.isAfter(medication.endedOn()));
    }

    private Medication lockMedication(long medicationId) {
        return jdbc.sql("""
                SELECT p.owner_user_id, m.started_on, m.ended_on, m.status
                FROM user_medications m JOIN medication_profiles p ON p.id = m.profile_id
                WHERE m.id = :id FOR UPDATE
                """).param("id", medicationId).query((rs, row) -> new Medication(rs.getLong("owner_user_id"),
                        rs.getObject("started_on", LocalDate.class), rs.getObject("ended_on", LocalDate.class),
                        "DELETED".equals(rs.getString("status")))).single();
    }

    private Schedule lockReminder(long reminderId) {
        return jdbc.sql("""
                SELECT local_time, time_zone, weekdays_mask, next_fire_at, is_active
                FROM medication_reminders WHERE id = :id AND reminder_type = :type FOR UPDATE
                """).param("id", reminderId).param("type", DOSE).query((rs, row) -> {
                    var nextFireAt = rs.getObject("next_fire_at", LocalDateTime.class);
                    return new Schedule(rs.getObject("local_time", LocalTime.class),
                            ZoneId.of(rs.getString("time_zone")), rs.getInt("weekdays_mask"),
                            nextFireAt == null ? null : nextFireAt.toInstant(ZoneOffset.UTC), rs.getBoolean("is_active"));
                }).optional().orElse(null);
    }

    private void finish(long id, String status, int attempts, Instant retryAt, Instant sentAt) {
        jdbc.sql("""
                UPDATE medication_push_deliveries
                SET status = :status, attempt_count = :attempts, next_attempt_at = :retryAt, sent_at = :sentAt
                WHERE id = :id
                """).param("id", id).param("status", status).param("attempts", attempts)
                .param("retryAt", utc(retryAt)).param("sentAt", utc(sentAt)).update();
    }

    private LocalDateTime utc(Instant time) {
        return time == null ? null : LocalDateTime.ofInstant(time, ZoneOffset.UTC);
    }

    private record DueReminder(long id, long medicationId) { }
    private record PendingDelivery(long id, long medicationId) { }
    private record Medication(long ownerId, LocalDate startedOn, LocalDate endedOn, boolean deleted) { }
    private record Schedule(LocalTime time, ZoneId zone, int weekdaysMask, Instant nextFireAt, boolean active) { }
    private record Delivery(long reminderId, long subscriptionId, long subscriptionVersion,
            Instant scheduledAt, int attempts) { }
    private record Recipient(String endpoint, String p256dh, String auth) { }
}
