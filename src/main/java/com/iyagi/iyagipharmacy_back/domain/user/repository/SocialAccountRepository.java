package com.iyagi.iyagipharmacy_back.domain.user.repository;

import com.iyagi.iyagipharmacy_back.global.exception.ErrorCode;
import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import org.springframework.dao.DuplicateKeyException;
import com.iyagi.iyagipharmacy_back.domain.auth.dto.SocialIdentity;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class SocialAccountRepository {
    private final JdbcClient jdbc;

    public SocialAccountRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void link(long userId, SocialIdentity identity) {
        try {
            jdbc.sql("""
                    INSERT INTO user_social_accounts (user_id, provider, provider_subject)
                    VALUES (:userId, :provider, :subject)
                    """)
                    .param("userId", userId)
                    .param("provider", identity.provider())
                    .param("subject", identity.subject())
                    .update();
        } catch (DuplicateKeyException ex) {
            throw new BusinessException(
                    ErrorCode.SOCIAL_ACCOUNT_ALREADY_LINKED);
        }
    }

    public Optional<Long> findUserId(String provider, String providerSubject) {
        return jdbc.sql("""
                SELECT user_id FROM user_social_accounts
                WHERE provider = :provider AND provider_subject = :subject
                """)
                .param("provider", provider)
                .param("subject", providerSubject)
                .query(Long.class)
                .optional();
    }
}
