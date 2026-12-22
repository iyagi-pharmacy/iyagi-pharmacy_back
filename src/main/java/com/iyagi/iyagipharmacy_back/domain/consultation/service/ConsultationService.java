package com.iyagi.iyagipharmacy_back.domain.consultation.service;

import com.iyagi.iyagipharmacy_back.domain.consultation.dto.ConsultationCard;
import com.iyagi.iyagipharmacy_back.domain.consultation.dto.ConsultationMessageRequest;
import com.iyagi.iyagipharmacy_back.domain.drug.service.InteractionService;
import com.iyagi.iyagipharmacy_back.domain.consultation.dto.ConsultationMessageResponse;
import com.iyagi.iyagipharmacy_back.domain.consultation.dto.ConversationDetailResponse;
import com.iyagi.iyagipharmacy_back.domain.consultation.dto.ConversationListResponse;

import com.iyagi.iyagipharmacy_back.domain.consultation.dto.ConsultationMode;
import static com.iyagi.iyagipharmacy_back.domain.consultation.service.PhotoSelection.number;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.Objects;
import java.util.Map;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;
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
    private final ApplicationEventPublisher eventPublisher;
    private final PhotoFiles photos;
    private final PhotoSelection selection;
    private final InteractionConsultation interactions;

    public ConsultationService(
            JdbcTemplate jdbc,
            ObjectMapper objectMapper,
            ApplicationEventPublisher eventPublisher,
            PhotoFiles photos,
            PhotoSelection selection,
            InteractionConsultation interactions
    ) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.eventPublisher = eventPublisher;
        this.photos = photos;
        this.selection = selection;
        this.interactions = interactions;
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
                SELECT id, mode, title, updated_at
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
                    rs.getString("mode"), rs.getString("title"),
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

        // 상담방 ID와 로그인 사용자 ID가 모두 일치하는 행만 조회한다.
        String sql = """
                    SELECT id, mode, title, updated_at, messages
                    FROM ai_conversations
                    WHERE id = ? AND user_id = ?
                """;

        return jdbc.query(sql, rs -> {
            // 조회된 행이 없으면 404, 행은 있지만 소유자가 다르면 403이다.
            if (!rs.next()) {
                throw new BusinessException(ErrorCode.CONVERSATION_NOT_FOUND);
            }

            // 소유권을 확인한 후에만 저장된 대화를 읽는다. JSON 배열의 순서가 대화 순서다.
            List<StoredMessage> history = objectMapper.readValue(
                    rs.getString("messages"),
                    new TypeReference<List<StoredMessage>>() {
                    }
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
                        entry.messageId(), entry.jobId(), entry.role(), entry.text(),
                        entry.createdAt(), displayAttachments, entry.replyErrorCode(), entry.selectedProductId()
                ));

                // 카드가 있는 메시지는 상세 응답의 results에도 담고, 원래 메시지 ID를 보존한다.
                if (entry.results() != null) {
                    for (ConsultationCard card : entry.results()) {
                        results.add(new ConversationDetailResponse.ResultCard(entry.messageId(), card));
                    }
                }
            }

            // 목록 조회와 동일한 시간대를 사용해 두 화면의 갱신 시각을 일치시킨다.
            var updatedAt = rs.getObject("updated_at", LocalDateTime.class)
                    .atZone(DB_ZONE)
                    .toOffsetDateTime();

            return new ConversationDetailResponse(
                    rs.getLong("id"), rs.getString("mode"), rs.getString("title"), updatedAt, messages, results
            );
        }, conversationId, userId);
    }

    // DB의 메시지 JSON에서 상세 화면에 필요한 필드만 읽는다.
    @JsonIgnoreProperties(ignoreUnknown = true)
    private record StoredMessage(
            long messageId,
            Long jobId,
            String role,
            String text,
            OffsetDateTime createdAt,
            List<StoredAttachment> attachments,
            List<ConsultationCard> results,
            String replyErrorCode,
            Long selectedProductId,
            String mode
    ) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record StoredAttachment(String fileName) {
    }

    private static final int CONTEXT_MESSAGES = 20;
    private static final int CONTEXT_TEXT_LENGTH = 1200;

    // 질문을 보낸 시점에 이미 화면에 표시될 수 있었던 메시지만 문맥에 포함한다.
    // 같은 방의 후속 작업이 먼저 완료돼도 미래 답변이 이 질문의 후보로 섞이지 않는다.
    @Transactional(readOnly = true)
    public List<ConversationTurn> historyBefore(long roomId, long questionId) {
        String json = jdbc.queryForObject("SELECT messages FROM ai_conversations WHERE id = ?", String.class, roomId);
        List<StoredMessage> entries = objectMapper.readValue(json, new TypeReference<List<StoredMessage>>() {});
        boolean photo = entries.stream().anyMatch(entry ->
                entry.messageId() == questionId && "PHOTO".equals(entry.mode()));
        var turns = new ArrayList<ConversationTurn>();
        for (StoredMessage entry : entries) {
            if (entry.messageId() >= questionId) {
                break;
            }
            // 사진 상담의 일반 질문에는 대화만 전달하고 품목 참조는 명시적인 후보 선택을 거친다.
            if ("INTERACTION".equals(entry.mode()) || photo != "PHOTO".equals(entry.mode())) continue;
            var candidates = photo || entry.results() == null || !"ASSISTANT".equals(entry.role())
                    ? List.<ConversationTurn.Candidate>of()
                    : entry.results().stream().map(c -> new ConversationTurn.Candidate(c.productId(), c.title())).toList();
            String text = entry.text() == null ? "" : entry.text();
            turns.add(new ConversationTurn(entry.messageId(), entry.role(),
                    text.substring(0, Math.min(text.length(), CONTEXT_TEXT_LENGTH)), candidates));
        }
        return turns.subList(Math.max(0, turns.size() - CONTEXT_MESSAGES), turns.size());
    }

    private record Cursor(LocalDateTime updatedAt, long id) {
    }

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

    public void requireOwner(long userId, long conversationId) {
        if (conversationId <= 0) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }

        // 상담방 ID만으로 소유자를 조회해야 '없는 방'과 '다른 사람의 방'을 구분할 수 있다.
        List<Long> ownerIds = jdbc.queryForList(
                "SELECT user_id FROM ai_conversations WHERE id = ?",
                Long.class,
                conversationId
        );

        // id는 기본키이므로 조회 결과는 0건 또는 1건이다.
        if (ownerIds.isEmpty()) {
            throw new BusinessException(ErrorCode.CONVERSATION_NOT_FOUND);
        }

        // userId에는 컨트롤러가 로그인 세션에서 꺼낸 사용자 ID를 전달한다.
        if (ownerIds.getFirst() != userId) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
    }

    @Transactional
    public void rename(long userId, long conversationId, String title) {
        requireOwner(userId, conversationId);
        if (title.isBlank() || title.length() > 50 || title.lines().count() > 1) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }
        jdbc.update("""
                UPDATE ai_conversations SET title = ?, title_source = 'MANUAL', updated_at = updated_at
                WHERE id = ? AND user_id = ?
                """, title, conversationId, userId);
    }

    // 사용자 메시지 저장
    @Transactional
    public ConsultationMessageResponse acceptMessage(
            long userId,
            long conversationId,
            ConsultationMessageRequest request
    ) {
        // 저장 경로 자체에서 권한을 확인한다. 타인의 요청이면 DB를 수정하기 전에 종료한다.
        requireOwner(userId, conversationId);

        boolean photo = request.mode() == ConsultationMode.PHOTO;
        boolean interaction = request.mode() == ConsultationMode.INTERACTION;
        if ((!interaction && request.productIds() != null)
                || (!photo && (request.fileId() != null || request.selectedProductId() != null))
                || (request.fileId() != null && request.selectedProductId() != null)) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }
        // 먼저 사진을 검사해 상담 행을 잠근 동안 디스크 읽기와 디코딩을 하지 않는다.
        if (request.fileId() != null) photos.verified(userId, request.fileId());

        String historyJson = jdbc.queryForObject("""
                SELECT messages
                FROM ai_conversations
                WHERE id = ? AND user_id = ?
                FOR UPDATE
                """, String.class, conversationId, userId);

        // 상세 조회용 DTO로 다시 저장하면 DTO에 없는 과거 첨부・카드 필드가 유실될 수 있다.
        // 기존 JSON의 필드를 보존하면서 배열 끝에 새 메시지만 추가한다.
        List<Map<String, Object>> history = objectMapper.readValue(
                historyJson,
                new TypeReference<List<Map<String, Object>>>() {
                }
        );

        // 같은 방에서 전송을 재시도하면 새 작업을 발행하지 않고 최초 접수 결과를 돌려준다.
        var ids = request.productIds() == null ? null : InteractionService.orderedIds(request.productIds());
        if (photo || interaction) {
            for (var entry : history) {
                if (!"USER".equals(entry.get("role")) || !request.clientMessageId().equals(entry.get("clientMessageId"))) continue;
                if (!request.mode().name().equals(entry.get("mode")) || !request.text().equals(entry.get("text"))
                        || !Objects.equals(ids, InteractionConsultation.idsOf(entry))
                        || !Objects.equals(request.fileId(), number(entry.get("fileId")))
                        || !Objects.equals(request.selectedProductId(), number(entry.get("requestedProductId")))) {
                    throw new BusinessException(ErrorCode.INVALID_INPUT);
                }
                return new ConsultationMessageResponse(number(entry.get("jobId")),
                        new ConsultationMessageResponse.Message(number(entry.get("messageId")), "USER",
                                request.text(), OffsetDateTime.parse((String) entry.get("createdAt"))));
            }
        }

        var selected = photo && request.fileId() == null
                ? selection.resolve(history, request.selectedProductId()) : null;

        long lastMessageId = history.stream()
                .mapToLong(entry -> ((Number) entry.get("messageId")).longValue())
                .max()
                .orElse(0L);

        long messageId = lastMessageId + 1;

        // 상담방 안에서 질문 메시지 ID를 해당 질문의 작업 ID로도 사용한다.
        long jobId = messageId;
        OffsetDateTime createdAt = OffsetDateTime.now(DB_ZONE);

        var question = new java.util.LinkedHashMap<String, Object>(Map.of(
                "messageId", messageId,
                "jobId", jobId,
                "role", "USER",
                "mode", request.mode().name(),
                "text", request.text(),
                "clientMessageId", request.clientMessageId(),
                "createdAt", createdAt.toString()
        ));
        if (request.fileId() != null) {
            question.put("fileId", request.fileId());
            question.put("attachments", List.of(Map.of("fileName", "상담 사진")));
        }
        // 명시적으로 요청한 값과 이전 질문에서 이어받은 값을 구분해 재전송 시에도 같은 응답을 준다.
        if (selected != null) question.put("selectedProductId", selected.productId());
        if (request.selectedProductId() != null) question.put("requestedProductId", request.selectedProductId());
        var context = interaction ? interactions.resolve(ids, history, question) : null;
        history.add(question);

        saveHistory(conversationId, history);

        var message = new ConsultationMessageResponse.Message(
                messageId, "USER", request.text(), createdAt
        );

        // 현재 트랜잭션에 질문 접수 이벤트를 등록한다.
        // 실제 SSE 전송은 이 메서드의 DB 변경이 커밋된 뒤 시작한다.
        eventPublisher.publishEvent(
                new ConsultationReplyWorker.MessageAccepted(conversationId, jobId, request.text(), userId, request.fileId(), selected, context)
        );

        return new ConsultationMessageResponse(jobId, message);
    }

    // 같은 상담방의 같은 질문은 한 워커만 처리를 시작할 수 있다.
    @Transactional
    public boolean tryStartReply(long conversationId, long jobId) {
        var history = lockHistory(conversationId);
        var question = unfinishedQuestion(history, jobId);
        if (question == null || Boolean.TRUE.equals(question.get("replyStarted"))) {
            return false;
        }
        question.put("replyStarted", true);
        saveHistory(conversationId, history);
        return true;
    }

    private List<Map<String, Object>> lockHistory(long conversationId) {
        String historyJson = jdbc.queryForObject("""
            SELECT messages
            FROM ai_conversations
            WHERE id = ?
            FOR UPDATE
            """, String.class, conversationId);

        return objectMapper.readValue(
                historyJson,
                new TypeReference<List<Map<String, Object>>>() {}
        );
    }

    // 행 잠금 아래에서 같은 작업의 완료와 실패가 서로 덮어쓰지 않도록 검사한다.
    private Map<String, Object> unfinishedQuestion(List<Map<String, Object>> history, long jobId) {
        Map<String, Object> question = null;

        for (Map<String, Object> entry : history) {
            // 과거 메시지에는 jobId가 없을 수 있다.
            if (!(entry.get("jobId") instanceof Number id) || id.longValue() != jobId) {
                continue;
            }

            // 이전 버전에서 이미 답변을 저장한 질문도 다시 실행하지 않는다.
            if ("ASSISTANT".equals(entry.get("role")) || entry.get("replyErrorCode") != null) {
                return null;
            }
            if ("USER".equals(entry.get("role"))) {
                question = entry;
            }
        }
        return question;
    }

    // 실행기 거절은 질문 접수의 AFTER_COMMIT 콜백에서도 발생할 수 있어 별도로 커밋한다.
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean markReplyFailed(long roomId, long jobId, boolean claimed) {
        var history = lockHistory(roomId);
        var question = unfinishedQuestion(history, jobId);
        if (question == null || (!claimed && Boolean.TRUE.equals(question.get("replyStarted")))) {
            return false;
        }
        question.put("replyErrorCode", ConsultationReplyWorker.FAILURE_CODE);
        saveHistory(roomId, history);
        return true;
    }

    // 해당 질문의 최종 답변을 처음 저장했으면 true, 이미 저장돼 있으면 false를 반환한다.
    @Transactional
    public boolean saveFinalReply(long conversationId, long jobId, String text, List<ConsultationCard> cards) {
        return saveFinalReply(conversationId, jobId, text, cards, null);
    }

    @Transactional
    public boolean saveFinalReply(long conversationId, long jobId, String text, List<ConsultationCard> cards,
                                  PhotoIdentification.Status photoStatus) {
        var history = lockHistory(conversationId);
        var question = unfinishedQuestion(history, jobId);
        if (question == null) {
            return false;
        }

        // 최종 카드와 접수 당시의 임시 판정을 중복 저장하지 않는다.
        if (cards.stream().anyMatch(card -> "INTERACTION".equals(card.type()))) {
            question.remove("interactionResult");
        }

        // 답변은 질문과 jobId를 공유하지만, 독립된 메시지이므로 새 messageId를 부여한다.
        long nextMessageId = history.stream()
                .mapToLong(entry -> ((Number) entry.get("messageId")).longValue())
                .max()
                .orElse(0L) + 1;

        history.add(Map.of(
                "messageId", nextMessageId,
                "jobId", jobId,
                "role", "ASSISTANT",
                "mode", Objects.toString(question.get("mode"), "SYMPTOM"),
                "text", text,
                "createdAt", OffsetDateTime.now(DB_ZONE).toString(),
                "results", cards
        ));

        saveHistory(conversationId, history);
        // 판독 불가 또는 판독 상태가 누락된 사진은 질문과 재촬영 안내를 외부 제목 모델로 보내지 않는다.
        if (question.get("fileId") != null && (photoStatus == null || photoStatus == PhotoIdentification.Status.UNREADABLE)) {
            return true;
        }
        boolean selected = question.get("selectedProductId") != null;
        if (jobId == 1 || (selected && question.get("requestedProductId") != null)) {
            eventPublisher.publishEvent(new ConversationTitles.Request(conversationId,
                    Objects.toString(question.get("text"), ""), text, "PHOTO".equals(question.get("mode")), selected,
                    cards.stream().map(ConsultationCard::name).filter(Objects::nonNull).limit(3).toList()));
        }
        return true;
    }

    // 수정된 대화 이력과 상담방 갱신 시각을 함께 저장한다.
    private void saveHistory(long conversationId, List<Map<String, Object>> history) {
        String updatedHistory = objectMapper.writeValueAsString(history);

        jdbc.update(connection -> {
            // H2에서는 JSON 문자열을 배열로 저장하기 위해 FORMAT JSON을 사용한다.
            boolean h2 = "H2".equals(connection.getMetaData().getDatabaseProductName());
            String sql = h2
                    ? "UPDATE ai_conversations SET messages = ? FORMAT JSON, updated_at = CURRENT_TIMESTAMP WHERE id = ?"
                    : "UPDATE ai_conversations SET messages = ?, updated_at = CURRENT_TIMESTAMP WHERE id = ?";

            PreparedStatement statement = connection.prepareStatement(sql);
            statement.setString(1, updatedHistory);
            statement.setLong(2, conversationId);
            return statement;
        });
    }
}
