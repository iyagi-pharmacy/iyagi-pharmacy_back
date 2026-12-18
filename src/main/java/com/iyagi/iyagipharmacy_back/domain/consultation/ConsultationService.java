package com.iyagi.iyagipharmacy_back.domain.consultation;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.Objects;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.jdbc.core.RowMapper;
import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import com.iyagi.iyagipharmacy_back.global.exception.ErrorCode;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Service
public class ConsultationService {

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public ConsultationService(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    // 상담 생성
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

    private static final int PAGE_SIZE = 20; // 기본 20건으로 설정
    private static final ZoneId DB_ZONE = ZoneId.of("Asia/Seoul");

    // 상담 조회
    @Transactional(readOnly = true)
    public ConversationListResponse list(long userId, String cursor) {
        // 로그인한 사용자의 상담만 조회
        String sql = """
            SELECT id, mode, updated_at
            FROM ai_conversations
            WHERE user_id = ?
            """;

        // 최근 갱신된 상담부터 조회하고, 갱신 시각이 같으면 ID가 큰 상담을 먼저 반환한다.
        String orderAndLimit = " ORDER BY updated_at DESC, id DESC LIMIT ?";

        // DB에서 읽은 갱신 시각에 시간대를 적용해 응답에 UTC 오프셋을 포함한다.
        RowMapper<ConversationListResponse.Item> mapper = (rs, rowNum) -> {
            LocalDateTime updatedAt = rs.getObject("updated_at", LocalDateTime.class);
            return new ConversationListResponse.Item(
                    rs.getLong("id"),
                    rs.getString("mode"),
                    updatedAt.atZone(DB_ZONE).toOffsetDateTime()
            );
        };

        // 다음 페이지가 있는지 확인하기 위해 페이지 크기보다 한 건 더 조회한다.
        List<ConversationListResponse.Item> rows;
        if (cursor == null) {
            rows = jdbc.query(sql + orderAndLimit, mapper, userId, PAGE_SIZE + 1);
        } else {
            Cursor after = parseCursor(cursor);
            // 이전 페이지의 마지막 상담보다 오래됐거나, 같은 시각이면서 ID가 작은 상담부터 이어서 조회한다.
            String afterCondition = """
                 AND (updated_at < ? OR (updated_at = ? AND id < ?))
                """;
            rows = jdbc.query(sql + afterCondition + orderAndLimit, mapper,
                    userId, after.updatedAt(), after.updatedAt(), after.id(), PAGE_SIZE + 1);
        }

        if (rows.size() <= PAGE_SIZE) {
            // 추가로 읽힌 행이 없으면 마지막 페이지이므로 다음 커서는 null이다.
            return new ConversationListResponse(rows, null);
        }

        // 추가로 읽은 한 건은 다음 페이지에 남기고, 실제 반환하는 마지막 상담으로 커서를 만든다.
        var items = rows.subList(0, PAGE_SIZE);
        var last = items.getLast();
        String nextCursor = last.updatedAt().toLocalDateTime() + "_" + last.conversationId();
        return new ConversationListResponse(items, nextCursor);
    }

    // 상담 상세 조회
    @Transactional(readOnly = true)
    public ConversationDetailResponse detail(long userId, long conversationId) {
        // 0이나 음수는 유효한 상담방 ID가 아니므로 400으로 처리한다.
        if (conversationId <= 0) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }

        String sql = """
            SELECT id, user_id, mode, updated_at, messages
            FROM ai_conversations
            WHERE id = ?
            """;

        return jdbc.query(sql, rs -> {
            // 조회된 행이 없으면 404, 행은 있지만 소유자가 다르면 403이다.
            if (!rs.next()) {
                throw new BusinessException(ErrorCode.CONVERSATION_NOT_FOUND);
            }
            if (rs.getLong("user_id") != userId) {
                throw new BusinessException(ErrorCode.FORBIDDEN);
            }

            // 소유권을 확인한 후에만 저장된 대화를 읽는다. JSON 배열의 순서가 대화 순서다.
            List<StoredMessage> history = objectMapper.readValue(
                    rs.getString("messages"),
                    new TypeReference<List<StoredMessage>>() {}
            );

            var messages = new ArrayList<ConversationDetailResponse.Message>();
            var results = new ArrayList<ConversationDetailResponse.ResultCard>();

            for (StoredMessage entry : history) {
                // 첨부가 없는 과거 메시지도 빈 배열로 복원한다.
                var attachments = entry.attachments() == null
                        ? List.<StoredAttachment>of()
                        : entry.attachments();

                var displayAttachments = attachments.stream()
                        .map(file -> new ConversationDetailResponse.Attachment(file.fileName()))
                        .toList();

                messages.add(new ConversationDetailResponse.Message(
                        entry.messageId(), entry.role(), entry.text(),
                        entry.createdAt(), displayAttachments
                ));

                // 카드가 있는 메시지는 상세 응답의 results에도 담고, 원래 메시지 ID를 보존한다.
                if (entry.results() != null) {
                    for (StoredResult card : entry.results()) {
                        results.add(new ConversationDetailResponse.ResultCard(
                                entry.messageId(), card.title(), card.description(),
                                card.sourceName(), card.sourceUrl()
                        ));
                    }
                }
            }

            // 목록 조회와 동일한 시간대를 사용해 두 화면의 갱신 시각을 일치시킨다.
            var updatedAt = rs.getObject("updated_at", LocalDateTime.class)
                    .atZone(DB_ZONE)
                    .toOffsetDateTime();

            return new ConversationDetailResponse(
                    rs.getLong("id"), rs.getString("mode"), updatedAt, messages, results
            );
        }, conversationId);
    }

    // DB의 메시지 JSON에서 상세 화면에 필요한 필드만 읽는다.
    @JsonIgnoreProperties(ignoreUnknown = true)
    private record StoredMessage(
            long messageId,
            String role,
            String text,
            OffsetDateTime createdAt,
            List<StoredAttachment> attachments,
            List<StoredResult> results
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record StoredAttachment(String fileName) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record StoredResult(
            String title,
            String description,
            String sourceName,
            String sourceUrl
    ) {}

    private record Cursor(LocalDateTime updatedAt, long id) {}

    private Cursor parseCursor(String value) {
        String[] parts = value.split("_", -1);
        if (parts.length != 2) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }

        try {
            LocalDateTime updatedAt = LocalDateTime.parse(parts[0]);
            long id = Long.parseLong(parts[1]);
            if (id <= 0) {
                throw new BusinessException(ErrorCode.INVALID_INPUT);
            }
            return new Cursor(updatedAt, id);
        } catch (DateTimeParseException | NumberFormatException e) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }
    }
}
