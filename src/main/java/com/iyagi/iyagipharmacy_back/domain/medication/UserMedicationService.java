package com.iyagi.iyagipharmacy_back.domain.medication;

import com.iyagi.iyagipharmacy_back.domain.user.entity.User;
import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import com.iyagi.iyagipharmacy_back.global.exception.ErrorCode;
import com.iyagi.iyagipharmacy_back.global.storage.FileStorageService;
import com.iyagi.iyagipharmacy_back.global.storage.ImageUploadValidator;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import org.springframework.core.io.Resource;
import org.springframework.http.MediaType;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class UserMedicationService {
    private static final String MEDICATIONS = """
            SELECT m.id, m.profile_id, m.drug_id, m.entered_name, d.name AS drug_name,
                   m.started_on, m.ended_on, m.prescribed_days, m.expires_on, m.status, m.image_storage_key
            FROM user_medications m LEFT JOIN drug_products d ON d.id = m.drug_id
            """;

    private final JdbcClient jdbc;
    private final MedicationProfileService profiles;
    private final FileStorageService storage;
    private final MedicationReminderService reminders;

    public UserMedicationService(JdbcClient jdbc, MedicationProfileService profiles, FileStorageService storage,
            MedicationReminderService reminders) {
        this.jdbc = jdbc;
        this.profiles = profiles;
        this.storage = storage;
        this.reminders = reminders;
    }

    @Transactional(readOnly = true)
    public List<Medication> list(User owner, long profileId) {
        profiles.requireOwned(owner, profileId);
        return jdbc.sql(MEDICATIONS + """
                WHERE m.profile_id = :profileId AND m.status <> 'DELETED'
                ORDER BY m.id DESC
                """).param("profileId", profileId).query(this::medication).list();
    }

    public Medication detail(User owner, long medicationId) {
        return jdbc.sql(MEDICATIONS + """
                JOIN medication_profiles p ON p.id = m.profile_id
                WHERE m.id = :medicationId AND p.owner_user_id = :ownerId AND m.status <> 'DELETED'
                """).param("medicationId", medicationId).param("ownerId", owner.getId())
                .query(this::medication).optional()
                .orElseThrow(() -> new BusinessException(ErrorCode.MEDICATION_NOT_FOUND));
    }

    private Medication medication(ResultSet rs, int row) throws SQLException {
        long id = rs.getLong("id");
        return new Medication(id, rs.getLong("profile_id"),
                rs.getObject("drug_id", Long.class), rs.getString("entered_name"), rs.getString("drug_name"),
                rs.getObject("started_on", LocalDate.class), rs.getObject("ended_on", LocalDate.class),
                rs.getObject("prescribed_days", Integer.class), rs.getObject("expires_on", LocalDate.class),
                rs.getString("status"), imageUrl(id, rs.getString("image_storage_key")));
    }

    @Transactional
    public Medication register(User owner, long profileId, Long drugId, String enteredName, LocalDate startedOn,
            LocalDate endedOn, Integer prescribedDays, LocalDate expiresOn, MultipartFile image) {
        profiles.requireOwned(owner, profileId);
        String manualName = validateInput(drugId, enteredName, startedOn, endedOn);
        String drugName = drugName(drugId, ErrorCode.DRUG_PRODUCT_NOT_FOUND);
        String imageKey = image == null ? null : storeImage(image);
        var key = new GeneratedKeyHolder();
        jdbc.sql("""
                INSERT INTO user_medications
                    (profile_id, drug_id, entered_name, started_on, ended_on, prescribed_days, expires_on, status, image_storage_key)
                VALUES (:profileId, :drugId, :enteredName, :startedOn, :endedOn, :prescribedDays, :expiresOn, 'ACTIVE', :imageKey)
                """).param("profileId", profileId).param("drugId", drugId).param("enteredName", manualName)
                .param("startedOn", startedOn).param("endedOn", endedOn).param("prescribedDays", prescribedDays)
                .param("expiresOn", expiresOn).param("imageKey", imageKey).update(key, "id");
        long medicationId = key.getKey().longValue();
        return new Medication(medicationId, profileId, drugId, manualName, drugName,
                startedOn, endedOn, prescribedDays, expiresOn, "ACTIVE", imageUrl(medicationId, imageKey));
    }

    @Transactional
    public Medication update(User owner, long medicationId, Long drugId, String enteredName, LocalDate startedOn,
            LocalDate endedOn, Integer prescribedDays, LocalDate expiresOn, MultipartFile image, boolean removeImage) {
        var current = jdbc.sql("""
                SELECT m.image_storage_key, m.started_on, m.ended_on
                FROM user_medications m JOIN medication_profiles p ON p.id = m.profile_id
                WHERE m.id = :medicationId AND p.owner_user_id = :ownerId AND m.status <> 'DELETED'
                FOR UPDATE
                """).param("medicationId", medicationId).param("ownerId", owner.getId())
                .query((rs, row) -> new CurrentMedication(rs.getString("image_storage_key"),
                        rs.getObject("started_on", LocalDate.class), rs.getObject("ended_on", LocalDate.class))).optional()
                .orElseThrow(() -> new BusinessException(ErrorCode.MEDICATION_NOT_FOUND));
        if (removeImage && image != null) {
            throw new BusinessException(ErrorCode.INVALID_MEDICATION_IMAGE);
        }
        String manualName = validateInput(drugId, enteredName, startedOn, endedOn);
        drugName(drugId, ErrorCode.INVALID_INPUT);
        String imageKey = current.key();
        if (removeImage) {
            imageKey = null;
        } else if (image != null) {
            imageKey = storeImage(image);
        }

        jdbc.sql("""
                UPDATE user_medications
                SET drug_id = :drugId, entered_name = :enteredName, started_on = :startedOn,
                    ended_on = :endedOn, prescribed_days = :prescribedDays, expires_on = :expiresOn,
                    image_storage_key = :imageKey
                WHERE id = :medicationId
                """).param("medicationId", medicationId).param("drugId", drugId).param("enteredName", manualName)
                .param("startedOn", startedOn).param("endedOn", endedOn).param("prescribedDays", prescribedDays)
                .param("expiresOn", expiresOn).param("imageKey", imageKey).update();
        if (current.key() != null && !Objects.equals(current.key(), imageKey)) {
            removeImageAfterCommit(current.key());
        }
        if (!startedOn.equals(current.startedOn()) || !Objects.equals(endedOn, current.endedOn())) {
            reminders.rescheduleForMedication(medicationId, startedOn, endedOn);
        }
        return detail(owner, medicationId);
    }

    private String validateInput(Long drugId, String enteredName, LocalDate startedOn, LocalDate endedOn) {
        String manualName = enteredName == null || enteredName.isBlank() ? null : enteredName.strip();
        if ((drugId == null) == (manualName == null) || endedOn != null && endedOn.isBefore(startedOn)) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }
        return manualName;
    }

    private String drugName(Long drugId, ErrorCode notFound) {
        if (drugId == null) return null;
        return jdbc.sql("SELECT name FROM drug_products WHERE id = :drugId")
                .param("drugId", drugId).query(String.class).optional()
                .orElseThrow(() -> new BusinessException(notFound));
    }

    private void removeImageAfterCommit(String key) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_COMMITTED) {
                    storage.delete(key);
                }
            }
        });
    }

    private record CurrentMedication(String key, LocalDate startedOn, LocalDate endedOn) { }

    public ImageFile image(User owner, long medicationId) {
        String key = jdbc.sql("""
                SELECT m.image_storage_key
                FROM user_medications m JOIN medication_profiles p ON p.id = m.profile_id
                WHERE m.id = :medicationId AND p.owner_user_id = :ownerId AND m.status <> 'DELETED'
                    AND m.image_storage_key IS NOT NULL
                """).param("medicationId", medicationId).param("ownerId", owner.getId())
                .query(String.class).optional()
                .orElseThrow(() -> new BusinessException(ErrorCode.MEDICATION_IMAGE_NOT_FOUND));
        try {
            return new ImageFile(storage.load(key), key.endsWith(".png") ? MediaType.IMAGE_PNG : MediaType.IMAGE_JPEG);
        } catch (BusinessException exception) {
            if (exception.getErrorCode() == ErrorCode.PARTNERSHIP_DOCUMENT_NOT_FOUND) {
                throw new BusinessException(ErrorCode.MEDICATION_IMAGE_NOT_FOUND);
            }
            throw exception;
        }
    }

    private String storeImage(MultipartFile image) {
        ImageUploadValidator.validate(image, ErrorCode.INVALID_MEDICATION_IMAGE);
        String key = storage.store(image, "medication-images").storageKey();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) {
                    storage.delete(key);
                }
            }
        });
        return key;
    }

    private String imageUrl(long medicationId, String imageKey) {
        return imageKey == null ? null : "/api/medications/" + medicationId + "/image";
    }

    public record ImageFile(Resource resource, MediaType contentType) { }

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
            jdbc.sql("""
                    UPDATE medication_reminders SET is_active = FALSE, next_fire_at = NULL
                    WHERE medication_id = :medicationId
                    """).param("medicationId", medicationId).update();
        }
    }

    public record Medication(long medicationId, long profileId, Long drugId, String enteredName, String drugName,
            LocalDate startedOn, LocalDate endedOn, Integer prescribedDays, LocalDate expiresOn, String status, String imageUrl) { }
}
