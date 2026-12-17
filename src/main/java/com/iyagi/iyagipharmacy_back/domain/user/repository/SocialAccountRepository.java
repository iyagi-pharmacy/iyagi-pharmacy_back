package com.iyagi.iyagipharmacy_back.domain.user.repository;

import com.iyagi.iyagipharmacy_back.global.exception.ErrorCode;
import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import org.springframework.dao.DuplicateKeyException;
import com.iyagi.iyagipharmacy_back.domain.auth.dto.SocialIdentity;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class SocialAccountRepository {
    private final JdbcClient jdbc;

    private final JdbcTemplate template;

    public SocialAccountRepository(DataSource dataSource) {
        this.template = new JdbcTemplate(dataSource);
        this.jdbc = JdbcClient.create(template);
    }

    public void requireReady() {
        try {
            if (Boolean.TRUE.equals(template.execute((ConnectionCallback<Boolean>) this::hasIdentityConstraint))) {
                return;
            }
        } catch (DataAccessException unavailable) {
            throw new BusinessException(ErrorCode.SOCIAL_SCHEMA_UNAVAILABLE);
        }
        throw new BusinessException(ErrorCode.SOCIAL_SCHEMA_UNAVAILABLE);
    }

    private boolean hasIdentityConstraint(Connection connection) throws SQLException {
        // 실제 조회 대상과 같은 테이블의 카탈로그·스키마·이름으로 고유 인덱스를 확인한다.
        try (var statement = connection.prepareStatement(
                "SELECT user_id, provider, provider_subject FROM user_social_accounts WHERE 1 = 0");
             var rows = statement.executeQuery()) {
            var table = rows.getMetaData();
            var indexes = new HashMap<String, List<String>>();
            try (var keys = connection.getMetaData().getIndexInfo(table.getCatalogName(1), table.getSchemaName(1),
                    table.getTableName(1), true, false)) {
                while (keys.next()) {
                    var column = keys.getString("COLUMN_NAME");
                    indexes.computeIfAbsent(keys.getString("INDEX_NAME"), ignored -> new ArrayList<>())
                            .add(column == null ? "" : column.toLowerCase(Locale.ROOT));
                }
            }
            return indexes.values().stream().anyMatch(columns -> columns.size() == 2
                    && columns.contains("provider") && columns.contains("provider_subject"));
        }
    }

    public void link(long userId, SocialIdentity identity) {
        requireReady();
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
