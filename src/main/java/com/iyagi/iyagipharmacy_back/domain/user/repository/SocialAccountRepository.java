package com.iyagi.iyagipharmacy_back.domain.user.repository;

import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class SocialAccountRepository {
    private final JdbcClient jdbc;

    public SocialAccountRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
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
