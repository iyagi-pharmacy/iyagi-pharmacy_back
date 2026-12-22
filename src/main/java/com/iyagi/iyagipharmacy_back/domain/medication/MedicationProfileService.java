package com.iyagi.iyagipharmacy_back.domain.medication;

import com.iyagi.iyagipharmacy_back.domain.user.entity.User;
import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import com.iyagi.iyagipharmacy_back.global.exception.ErrorCode;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MedicationProfileService {
    private final JdbcClient jdbc;

    public MedicationProfileService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public List<Profile> list(User owner) {
        long ownerId = owner.getId();

        // 같은 회원의 첫 조회를 직렬화해 본인 프로필 중복 삽입을 막는다.
        String selfName = jdbc.sql("SELECT full_name FROM users WHERE id = :ownerId FOR UPDATE")
                .param("ownerId", ownerId).query(String.class).single();
        boolean hasSelf = jdbc.sql("""
                SELECT id FROM medication_profiles
                WHERE owner_user_id = :ownerId AND relationship = 'SELF' LIMIT 1
                """).param("ownerId", ownerId).query(Long.class).optional().isPresent();
        if (!hasSelf) {
            insert(ownerId, selfName, "SELF");
        }
        return jdbc.sql("""
                SELECT id, display_name, relationship FROM medication_profiles
                WHERE owner_user_id = :ownerId
                ORDER BY CASE WHEN relationship = 'SELF' THEN 0 ELSE 1 END, id
                """).param("ownerId", ownerId)
                .query((rs, row) -> new Profile(rs.getLong("id"), rs.getString("display_name"),
                        rs.getString("relationship")))
                .list();
    }

    void requireOwned(User owner, long profileId) {
        jdbc.sql("SELECT id FROM medication_profiles WHERE id = :profileId AND owner_user_id = :ownerId")
                .param("profileId", profileId).param("ownerId", owner.getId())
                .query(Long.class).optional()
                .orElseThrow(() -> new BusinessException(ErrorCode.MEDICATION_PROFILE_NOT_FOUND));
    }

    public Profile addFamily(User owner, String name, FamilyRelationship relationship) {
        return insert(owner.getId(), name.strip(), relationship.name());
    }

    private Profile insert(long ownerId, String displayName, String relationship) {
        var key = new GeneratedKeyHolder();
        jdbc.sql("""
                INSERT INTO medication_profiles (owner_user_id, display_name, relationship)
                VALUES (:ownerId, :name, :relationship)
                """).param("ownerId", ownerId).param("name", displayName)
                .param("relationship", relationship).update(key, "id");
        return new Profile(key.getKey().longValue(), displayName, relationship);
    }

    public enum FamilyRelationship {
        PARENT, SPOUSE, CHILD, SIBLING, OTHER
    }

    public record Profile(long profileId, String name, String relationship) { }
}
