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
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.stream.IntStream;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MedicationReminderService {
    static final String DOSE = "DOSE";
    private static final ZoneId DEFAULT_ZONE = ZoneId.of("Asia/Seoul");
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm");

    private final JdbcClient jdbc;

    public MedicationReminderService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public List<Reminder> list(User owner, long medicationId) {
        var period = requireMedication(owner, medicationId, false);
        Instant now = Instant.now();
        return jdbc.sql("""
                SELECT id, local_time, time_zone, weekdays_mask, is_active
                FROM medication_reminders
                WHERE medication_id = :medicationId AND reminder_type = :type
                ORDER BY local_time, id
                """).param("medicationId", medicationId).param("type", DOSE)
                .query((rs, row) -> {
                    LocalTime time = rs.getObject("local_time", LocalTime.class);
                    ZoneId zone = ZoneId.of(rs.getString("time_zone"));
                    int mask = rs.getInt("weekdays_mask");
                    boolean active = rs.getBoolean("is_active");
                    var next = active ? nextTriggerAt(now, period.startedOn(), period.endedOn(), time, zone, mask) : null;
                    return view(rs.getLong("id"), medicationId, time, zone, mask, active, next);
                })
                .list();
    }

    @Transactional
    public Reminder register(User owner, long medicationId, LocalTime localTime, List<Integer> weekdays, String timeZone) {
        // 복용약 삭제·수정과 동일한 행을 잠가 등록 시점의 복용 기간을 확정한다.
        var period = requireMedication(owner, medicationId, true);
        ZoneId zone = zone(timeZone);
        int mask = weekdayMask(weekdays);
        var next = nextTriggerAt(Instant.now(), period.startedOn(), period.endedOn(), localTime, zone, mask);
        // MySQL DATETIME에는 시간대가 없으므로 UTC로 정규화해서 저장한다.
        LocalDateTime nextFireAt = next == null ? null : LocalDateTime.ofInstant(next, ZoneOffset.UTC);
        var key = new GeneratedKeyHolder();
        jdbc.sql("""
                INSERT INTO medication_reminders
                    (medication_id, reminder_type, local_time, time_zone, next_fire_at, is_active, weekdays_mask)
                VALUES (:medicationId, :type, :localTime, :timeZone, :nextFireAt, TRUE, :mask)
                """).param("medicationId", medicationId).param("type", DOSE).param("localTime", localTime)
                .param("timeZone", zone.getId()).param("nextFireAt", nextFireAt).param("mask", mask).update(key, "id");
        return view(key.getKey().longValue(), medicationId, localTime, zone, mask, true, next);
    }

    private static int weekdayMask(List<Integer> weekdays) {
        return weekdays.stream().mapToInt(day -> 1 << (day - 1)).reduce(0, (left, right) -> left | right);
    }

    @Transactional
    public Reminder update(User owner, long id, LocalTime time, List<Integer> weekdays, boolean active) {
        var current = lockOwnedReminder(owner, id);
        int mask = weekdayMask(weekdays);
        var period = current.period();
        Instant next = active ? nextTriggerAt(Instant.now(), period.startedOn(), period.endedOn(),
                time, current.zone(), mask) : null;
        if (!active || !time.equals(current.time()) || mask != current.mask()) {
            jdbc.sql("""
                    UPDATE medication_push_deliveries SET status = 'SKIPPED', next_attempt_at = NULL
                    WHERE reminder_id = :id AND status = 'PENDING'
                    """).param("id", id).update();
        }
        jdbc.sql("""
                UPDATE medication_reminders
                SET local_time = :time, weekdays_mask = :mask, is_active = :active, next_fire_at = :next
                WHERE id = :id
                """).param("time", time).param("mask", mask).param("active", active)
                .param("next", next == null ? null : LocalDateTime.ofInstant(next, ZoneOffset.UTC))
                .param("id", id).update();
        return view(id, current.medicationId(), time, current.zone(), mask, active, next);
    }

    @Transactional
    public void delete(User owner, long id) {
        lockOwnedReminder(owner, id);
        jdbc.sql("DELETE FROM medication_push_deliveries WHERE reminder_id = :id").param("id", id).update();
        jdbc.sql("DELETE FROM medication_reminders WHERE id = :id").param("id", id).update();
    }

    private record OwnedReminder(long medicationId, MedicationPeriod period, LocalTime time, ZoneId zone, int mask) { }

    private OwnedReminder lockOwnedReminder(User owner, long id) {
        // 발송 스케줄러와 동일하게 복용약을 먼저 잠근 뒤 해당 알림을 다시 확인한다.
        long medicationId = jdbc.sql("""
                SELECT r.medication_id FROM medication_reminders r
                JOIN user_medications m ON m.id = r.medication_id
                JOIN medication_profiles p ON p.id = m.profile_id
                WHERE r.id = :id AND r.reminder_type = :type AND p.owner_user_id = :owner AND m.status <> 'DELETED'
                """).param("id", id).param("type", DOSE).param("owner", owner.getId()).query(Long.class)
                .optional().orElseThrow(() -> new BusinessException(ErrorCode.REMINDER_NOT_FOUND));
        var period = requireMedication(owner, medicationId, true);
        return jdbc.sql("""
                SELECT local_time, time_zone, weekdays_mask FROM medication_reminders
                WHERE id = :id AND medication_id = :medicationId AND reminder_type = :type FOR UPDATE
                """).param("id", id).param("medicationId", medicationId).param("type", DOSE)
                .query((rs, row) -> new OwnedReminder(medicationId, period, rs.getObject("local_time", LocalTime.class),
                        ZoneId.of(rs.getString("time_zone")), rs.getInt("weekdays_mask")))
                .optional().orElseThrow(() -> new BusinessException(ErrorCode.REMINDER_NOT_FOUND));
    }

    void rescheduleForMedication(long medicationId, LocalDate startedOn, LocalDate endedOn) {
        Instant now = Instant.now();
        jdbc.sql("""
                SELECT id, local_time, time_zone, weekdays_mask FROM medication_reminders
                WHERE medication_id = :medicationId AND reminder_type = :type AND is_active = TRUE
                """).param("medicationId", medicationId).param("type", DOSE)
                .query((rs, row) -> new Schedule(rs.getLong("id"), rs.getObject("local_time", LocalTime.class),
                        ZoneId.of(rs.getString("time_zone")), rs.getInt("weekdays_mask")))
                .list().forEach(schedule -> {
                    Instant next = nextTriggerAt(now, startedOn, endedOn, schedule.time(), schedule.zone(), schedule.mask());
                    jdbc.sql("UPDATE medication_reminders SET next_fire_at = :next WHERE id = :id")
                            .param("next", next == null ? null : LocalDateTime.ofInstant(next, ZoneOffset.UTC))
                            .param("id", schedule.id()).update();
                });
    }

    private record Schedule(long id, LocalTime time, ZoneId zone, int mask) { }

    private MedicationPeriod requireMedication(User owner, long medicationId, boolean lock) {
        return jdbc.sql("""
                SELECT m.started_on, m.ended_on
                FROM user_medications m JOIN medication_profiles p ON p.id = m.profile_id
                WHERE m.id = :medicationId AND p.owner_user_id = :ownerId AND m.status <> 'DELETED'
                """ + (lock ? " FOR UPDATE" : ""))
                .param("medicationId", medicationId).param("ownerId", owner.getId())
                .query((rs, row) -> new MedicationPeriod(rs.getObject("started_on", LocalDate.class),
                        rs.getObject("ended_on", LocalDate.class)))
                .optional().orElseThrow(() -> new BusinessException(ErrorCode.MEDICATION_NOT_FOUND));
    }

    static Instant nextTriggerAt(Instant now, LocalDate startedOn, LocalDate endedOn, LocalTime time,
            ZoneId zone, int mask) {
        LocalDate today = now.atZone(zone).toLocalDate();
        LocalDate firstDay = startedOn.isAfter(today) ? startedOn : today;
        for (int offset = 0; offset <= 7; offset++) {
            LocalDate day = firstDay.plusDays(offset);
            if (endedOn != null && day.isAfter(endedOn)) return null;
            if ((mask & (1 << (day.getDayOfWeek().getValue() - 1))) == 0) continue;
            Instant candidate = day.atTime(time).atZone(zone).toInstant();
            if (candidate.isAfter(now)) return candidate;
        }
        return null;
    }

    private static ZoneId zone(String value) {
        if (value == null) return DEFAULT_ZONE;
        if (!ZoneId.getAvailableZoneIds().contains(value)) throw new BusinessException(ErrorCode.INVALID_INPUT);
        return ZoneId.of(value);
    }

    private static Reminder view(long id, long medicationId, LocalTime time, ZoneId zone, int mask,
            boolean active, Instant next) {
        List<Integer> weekdays = IntStream.rangeClosed(1, 7)
                .filter(day -> (mask & (1 << (day - 1))) != 0).boxed().toList();
        return new Reminder(id, medicationId, DOSE, time.format(TIME_FORMAT), weekdays, zone.getId(), active, next);
    }

    private record MedicationPeriod(LocalDate startedOn, LocalDate endedOn) { }

    public record Reminder(long reminderId, long medicationId, String reminderType, String localTime,
            List<Integer> weekdays, String timeZone, boolean active, Instant nextTriggerAt) { }
}
