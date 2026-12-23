package com.iyagi.iyagipharmacy_back.domain.medication;

import com.iyagi.iyagipharmacy_back.domain.user.entity.User;
import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import com.iyagi.iyagipharmacy_back.global.exception.ErrorCode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MedicationDoseService {
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final String SCHEDULES = """
            SELECT r.id, r.medication_id, r.local_time, r.time_zone, r.weekdays_mask,
                   m.started_on, m.ended_on, COALESCE(d.name, m.entered_name) AS medication_name
            FROM user_medications m JOIN medication_reminders r ON r.medication_id = m.id
            LEFT JOIN drug_products d ON d.id = m.drug_id
            WHERE m.profile_id = :profile AND m.status = 'ACTIVE'
              AND r.reminder_type = 'DOSE' AND r.is_active = TRUE
            """;

    private final JdbcClient jdbc;
    private final MedicationProfileService profiles;

    public MedicationDoseService(JdbcClient jdbc, MedicationProfileService profiles) {
        this.jdbc = jdbc;
        this.profiles = profiles;
    }

    @Transactional(readOnly = true)
    public Optional<Dose> next(User owner, long profileId) {
        profiles.requireOwned(owner, profileId);
        Instant now = Instant.now();
        var taken = jdbc.sql("""
                SELECT t.reminder_id, t.scheduled_at FROM medication_dose_records t
                JOIN user_medications m ON m.id = t.medication_id
                WHERE m.profile_id = :profile AND t.scheduled_at >= :start AND t.scheduled_at < :end
                """).param("profile", profileId).param("start", utc(now.truncatedTo(ChronoUnit.MINUTES)))
                .param("end", utc(tomorrow(now)))
                .query((rs, row) -> new Occurrence(rs.getLong("reminder_id"),
                        rs.getObject("scheduled_at", LocalDateTime.class).toInstant(ZoneOffset.UTC))).set();
        return jdbc.sql(SCHEDULES).param("profile", profileId).query(Schedule.class).list().stream()
                .flatMap(schedule -> schedule.nextUntaken(now, taken).stream())
                .min(Comparator.comparing(Dose::scheduledAt).thenComparingLong(Dose::reminderId));
    }

    @Transactional
    public void take(User owner, long profileId, long reminderId, Instant scheduledAt) {
        profiles.requireOwned(owner, profileId);
        // 발송 및 수정과 같은 순서로 복용약을 먼저 잠근다.
        long medicationId = jdbc.sql("""
                SELECT m.id FROM user_medications m JOIN medication_reminders r ON r.medication_id = m.id
                WHERE m.profile_id = :profile AND r.id = :id
                """).param("profile", profileId).param("id", reminderId).query(Long.class)
                .optional().orElseThrow(() -> new BusinessException(ErrorCode.REMINDER_NOT_FOUND));
        jdbc.sql("SELECT id FROM user_medications WHERE id = :id FOR UPDATE")
                .param("id", medicationId).query(Long.class).single();
        var schedule = jdbc.sql(SCHEDULES + " AND r.id = :id FOR UPDATE")
                .param("profile", profileId).param("id", reminderId).query(Schedule.class)
                .optional().orElseThrow(() -> new BusinessException(ErrorCode.REMINDER_NOT_FOUND));
        Instant now = Instant.now();
        if (schedule.today(now).filter(dose -> dose.scheduledAt().equals(scheduledAt)).isEmpty()) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }
        jdbc.sql("""
                INSERT INTO medication_dose_records (reminder_id, scheduled_at, medication_id, taken_at)
                VALUES (:id, :scheduled, :medication, :now)
                ON DUPLICATE KEY UPDATE taken_at = medication_dose_records.taken_at
                """).param("id", reminderId).param("scheduled", utc(scheduledAt))
                .param("medication", medicationId).param("now", utc(now)).update();
        jdbc.sql("""
                UPDATE medication_push_deliveries SET status = 'SKIPPED', next_attempt_at = NULL
                WHERE reminder_id = :id AND scheduled_at = :scheduled AND status = 'PENDING'
                """).param("id", reminderId).param("scheduled", utc(scheduledAt)).update();
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static Instant tomorrow(Instant now) {
        return now.atZone(SEOUL).toLocalDate().plusDays(1).atStartOfDay(SEOUL).toInstant();
    }

    record Schedule(long id, long medicationId, LocalTime localTime, String timeZone, int weekdaysMask,
                    LocalDate startedOn, LocalDate endedOn, String medicationName) {
        Optional<Dose> today(Instant now) {
            return nextUntaken(now, Set.of()).filter(dose -> dose.scheduledAt().isBefore(tomorrow(now)));
        }

        private Optional<Dose> nextUntaken(Instant now, Set<Occurrence> taken) {
            // 현재 분을 포함하고, 완료한 회차만 건너뛰어 같은 알림의 다음 반복일도 비교한다.
            Instant cursor = now.truncatedTo(ChronoUnit.MINUTES).minusNanos(1);
            ZoneId zone = ZoneId.of(timeZone);
            while (true) {
                Instant next = MedicationReminderService.nextTriggerAt(cursor, startedOn, endedOn,
                        localTime, zone, weekdaysMask);
                if (next == null) return Optional.empty();
                if (!taken.contains(new Occurrence(id, next))) {
                    return Optional.of(new Dose(id, medicationId, medicationName, next));
                }
                cursor = next;
            }
        }
    }

    private record Occurrence(long reminderId, Instant scheduledAt) { }
    public record Dose(long reminderId, long medicationId, String medicationName, Instant scheduledAt) { }
}
