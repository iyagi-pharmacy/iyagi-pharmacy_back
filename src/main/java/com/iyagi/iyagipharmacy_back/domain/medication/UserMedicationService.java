package com.iyagi.iyagipharmacy_back.domain.medication;

import com.iyagi.iyagipharmacy_back.domain.user.entity.User;
import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import com.iyagi.iyagipharmacy_back.global.exception.ErrorCode;
import java.time.LocalDate;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class UserMedicationService {
    private final JdbcClient jdbc;
    private final MedicationProfileService profiles;

    public UserMedicationService(JdbcClient jdbc, MedicationProfileService profiles) {
        this.jdbc = jdbc;
        this.profiles = profiles;
    }

    @Transactional(readOnly = true)
    public List<Medication> list(User owner, long profileId) {
        profiles.requireOwned(owner, profileId);
        return jdbc.sql("""
                SELECT m.id, m.profile_id, m.drug_id, m.entered_name, d.name AS drug_name,
                       m.started_on, m.ended_on, m.prescribed_days, m.expires_on, m.status
                FROM user_medications m LEFT JOIN drug_products d ON d.id = m.drug_id
                WHERE m.profile_id = :profileId AND m.status <> 'DELETED'
                ORDER BY m.id DESC
                """).param("profileId", profileId)
                .query((rs, row) -> new Medication(rs.getLong("id"), rs.getLong("profile_id"),
                        rs.getObject("drug_id", Long.class), rs.getString("entered_name"),
                        rs.getString("drug_name"), rs.getObject("started_on", LocalDate.class),
                        rs.getObject("ended_on", LocalDate.class), rs.getObject("prescribed_days", Integer.class),
                        rs.getObject("expires_on", LocalDate.class), rs.getString("status")))
                .list();
    }

    @Transactional
    public Medication register(User owner, long profileId, Long drugId, String enteredName, LocalDate startedOn,
            LocalDate endedOn, Integer prescribedDays, LocalDate expiresOn) {
        profiles.requireOwned(owner, profileId);
        String manualName = enteredName == null || enteredName.isBlank() ? null : enteredName.strip();
        if ((drugId == null) == (manualName == null) || endedOn != null && endedOn.isBefore(startedOn)) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }

        String drugName = null;
        if (drugId != null) {
            drugName = jdbc.sql("SELECT name FROM drug_products WHERE id = :drugId")
                    .param("drugId", drugId).query(String.class).optional()
                    .orElseThrow(() -> new BusinessException(ErrorCode.DRUG_PRODUCT_NOT_FOUND));
        }
        var key = new GeneratedKeyHolder();
        jdbc.sql("""
                INSERT INTO user_medications
                    (profile_id, drug_id, entered_name, started_on, ended_on, prescribed_days, expires_on, status)
                VALUES (:profileId, :drugId, :enteredName, :startedOn, :endedOn, :prescribedDays, :expiresOn, 'ACTIVE')
                """).param("profileId", profileId).param("drugId", drugId).param("enteredName", manualName)
                .param("startedOn", startedOn).param("endedOn", endedOn).param("prescribedDays", prescribedDays)
                .param("expiresOn", expiresOn).update(key, "id");
        return new Medication(key.getKey().longValue(), profileId, drugId, manualName, drugName,
                startedOn, endedOn, prescribedDays, expiresOn, "ACTIVE");
    }

    @Transactional
    public void delete(User owner, long medicationId) {
        String status = jdbc.sql("""
                SELECT m.status
                FROM user_medications m JOIN medication_profiles p ON p.id = m.profile_id
                WHERE m.id = :medicationId AND p.owner_user_id = :ownerId
                FOR UPDATE
                """).param("medicationId", medicationId).param("ownerId", owner.getId())
                .query(String.class).optional()
                .orElseThrow(() -> new BusinessException(ErrorCode.MEDICATION_NOT_FOUND));
        if (!"DELETED".equals(status)) {
            jdbc.sql("UPDATE user_medications SET status = 'DELETED' WHERE id = :medicationId")
                    .param("medicationId", medicationId).update();
        }
    }

    public record Medication(long medicationId, long profileId, Long drugId, String enteredName, String drugName,
            LocalDate startedOn, LocalDate endedOn, Integer prescribedDays, LocalDate expiresOn, String status) { }
}
