package com.iyagi.iyagipharmacy_back.domain.consultation;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.Objects;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ConsultationService {

    private final JdbcTemplate jdbc;

    public ConsultationService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public long create(long userId, String mode) {
        String sql = """
                INSERT INTO ai_conversations
                    (user_id, mode, messages, created_at, updated_at)
                VALUES
                    (?, ?, JSON_ARRAY(), CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """;

        var keys = new GeneratedKeyHolder();

        jdbc.update(connection -> {
            PreparedStatement statement =
                    connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
            statement.setLong(1, userId);
            statement.setString(2, mode);
            return statement;
        }, keys);

        return Objects.requireNonNull(keys.getKey(), "상담방 ID가 반환되지 않았습니다.")
                .longValue();
    }
}