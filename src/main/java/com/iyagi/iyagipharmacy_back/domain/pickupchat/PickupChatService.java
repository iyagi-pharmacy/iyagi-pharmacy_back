package com.iyagi.iyagipharmacy_back.domain.pickupchat;

import com.iyagi.iyagipharmacy_back.domain.user.entity.User;
import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import com.iyagi.iyagipharmacy_back.global.exception.ErrorCode;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PickupChatService {
    private static final String ROOMS = """
            SELECT c.id, r.id AS reservation_id, r.status, r.consumer_id, p.staff_user_id,
                   p.name AS pharmacy_name, u.full_name AS consumer_name, r.request_memo
            FROM pickup_chat_rooms c
            JOIN pickup_reservations r ON r.id = c.reservation_id
            JOIN pharmacies p ON p.id = r.pharmacy_id
            JOIN users u ON u.id = r.consumer_id
            """;
    private static final String MESSAGES = """
            SELECT id, room_id, sender_user_id, body, sent_at FROM pickup_chat_messages
            """;
    private final JdbcClient jdbc;

    public PickupChatService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public RoomPage list(User user, int page, int size) {
        validateSize(size);
        if (page < 0) throw new BusinessException(ErrorCode.INVALID_INPUT);
        boolean staff = isStaff(user);
        String participant = staff ? "p.staff_user_id" : "r.consumer_id";
        var rooms = jdbc.sql(ROOMS + " WHERE " + participant + """
                 = :userId AND r.status IN ('CONFIRMED', 'CANCELLED', 'COMPLETED')
                ORDER BY c.id DESC LIMIT :limit OFFSET :offset
                """).param("userId", user.getId()).param("limit", size + 1)
                .param("offset", (long) page * size).query(RoomAccess.class).list();
        return new RoomPage(rooms.stream().limit(size).map(room -> view(room, staff)).toList(),
                page, size, rooms.size() > size);
    }

    public RoomDetail byReservation(User user, long reservationId) {
        var access = access(user, reservationId, true, false);
        boolean staff = isStaff(user);
        var room = view(access, staff);
        var participants = jdbc.sql("""
                SELECT id, nickname, profile_image_storage_key FROM users
                WHERE id = :consumerId OR id = :staffId ORDER BY id
                """).param("consumerId", access.consumerId()).param("staffId", access.staffUserId())
                .query((rs, row) -> {
                    long id = rs.getLong("id");
                    String url = rs.getString("profile_image_storage_key") == null ? null
                            : "/api/chat-rooms/" + room.roomId() + "/participants/" + id + "/profile-image";
                    return new Participant(id, rs.getString("nickname"), url);
                }).list();
        return new RoomDetail(room.roomId(), room.reservationId(), room.reservationStatus(), room.counterpartName(),
                room.canSend(), room.lastMessage(), access.requestMemo(), staff && room.canSend(), participants);
    }

    String profileImageKey(User user, long roomId, long participantId) {
        var room = access(user, roomId, false, false);
        if (participantId != room.consumerId() && !Long.valueOf(participantId).equals(room.staffUserId()))
            throw new BusinessException(ErrorCode.PROFILE_IMAGE_NOT_FOUND);
        return jdbc.sql("SELECT profile_image_storage_key FROM users WHERE id = :id")
                .param("id", participantId).query(String.class).optional()
                .orElseThrow(() -> new BusinessException(ErrorCode.PROFILE_IMAGE_NOT_FOUND));
    }

    public void requireRead(User user, long roomId) {
        access(user, roomId, false, false);
    }

    public History history(User user, long roomId, Long cursor, int size) {
        validateSize(size);
        var room = access(user, roomId, false, false);
        var query = jdbc.sql(MESSAGES + " WHERE room_id = :roomId" + (cursor == null ? "" : """
                 AND (sent_at, id) < (SELECT sent_at, id FROM pickup_chat_messages
                                      WHERE room_id = :roomId AND id = :cursor)
                """) + " ORDER BY sent_at DESC, id DESC LIMIT :limit")
                .param("roomId", roomId).param("limit", size + 1);
        if (cursor != null) {
            if (cursor < 1 || !jdbc.sql("SELECT id FROM pickup_chat_messages WHERE room_id = :roomId AND id = :id")
                    .param("roomId", roomId).param("id", cursor).query(Long.class).optional().isPresent()) {
                throw new BusinessException(ErrorCode.INVALID_INPUT);
            }
            query.param("cursor", cursor);
        }
        var rows = query.query(PickupChatService::message).list();
        boolean hasNext = rows.size() > size;
        var items = rows.subList(0, Math.min(size, rows.size()));
        return new History(items, hasNext ? items.getLast().messageId() : null, hasNext,
                room.status(), room.canSend());
    }

    @Transactional
    public ChatMessage send(User user, long roomId, String content) {
        if (content == null || content.isBlank() || content.length() > 2000) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }
        // 예약 취소·완료와 동일한 예약 행을 잠가 상태 검사와 저장을 직렬화한다.
        var room = access(user, roomId, false, true);
        if (!room.canSend()) throw new BusinessException(ErrorCode.INVALID_RESERVATION_STATUS);
        var key = new GeneratedKeyHolder();
        jdbc.sql("""
                INSERT INTO pickup_chat_messages (room_id, sender_user_id, body)
                VALUES (:roomId, :senderId, :body)
                """).param("roomId", roomId).param("senderId", user.getId()).param("body", content.strip())
                .update(key, "id");
        return jdbc.sql(MESSAGES + " WHERE id = :id").param("id", key.getKey().longValue())
                .query(PickupChatService::message).single();
    }

    private RoomAccess access(User user, long id, boolean byReservation, boolean lock) {
        boolean staff = isStaff(user);
        var lookup = byReservation ? "r.id" : "c.id";
        var room = jdbc.sql(ROOMS + " WHERE " + lookup + " = :id" + (lock ? " FOR UPDATE" : ""))
                .param("id", id).query(RoomAccess.class).optional()
                .orElseThrow(() -> new BusinessException(ErrorCode.CHAT_ROOM_NOT_FOUND));
        Long participant = staff ? room.staffUserId() : Long.valueOf(room.consumerId());
        if (!user.getId().equals(participant)) throw new BusinessException(ErrorCode.RESERVATION_ACCESS_DENIED);
        switch (room.status()) {
            case "CONFIRMED", "CANCELLED", "COMPLETED" -> { return room; }
            default -> throw new BusinessException(ErrorCode.INVALID_RESERVATION_STATUS);
        }
    }

    private Room view(RoomAccess room, boolean staff) {
        var lastMessage = jdbc.sql(MESSAGES + " WHERE room_id = :roomId ORDER BY sent_at DESC, id DESC LIMIT 1")
                .param("roomId", room.id()).query(PickupChatService::message).optional().orElse(null);
        return new Room(room.id(), room.reservationId(), room.status(),
                staff ? room.consumerName() : room.pharmacyName(), room.canSend(), lastMessage);
    }

    private static ChatMessage message(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        return new ChatMessage(rs.getLong("id"), rs.getLong("room_id"), rs.getLong("sender_user_id"),
                rs.getString("body"), rs.getTimestamp("sent_at").toLocalDateTime().atOffset(ZoneOffset.ofHours(9)));
    }

    private static boolean isStaff(User user) {
        if (user == null) throw new BusinessException(ErrorCode.UNAUTHENTICATED);
        return switch (user.getRole()) {
            case PHARMACY_STAFF -> true;
            case CONSUMER -> false;
            default -> throw new BusinessException(ErrorCode.ACCESS_DENIED);
        };
    }

    private static void validateSize(int size) {
        if (size < 1 || size > 100) throw new BusinessException(ErrorCode.INVALID_INPUT);
    }

    record RoomAccess(long id, long reservationId, String status, long consumerId, Long staffUserId,
            String pharmacyName, String consumerName, String requestMemo) {
        boolean canSend() { return "CONFIRMED".equals(status); }
    }

    public record ChatMessage(long messageId, long roomId, long senderId, String content, OffsetDateTime sentAt) { }
    public record Room(long roomId, long reservationId, String reservationStatus, String counterpartName,
            boolean canSend, ChatMessage lastMessage) { }
    public record Participant(long userId, String displayId, String profileImageUrl) { }
    public record RoomDetail(long roomId, long reservationId, String reservationStatus, String counterpartName,
            boolean canSend, ChatMessage lastMessage, String requestMemo, boolean canEditRequestMemo,
            List<Participant> participants) { }
    public record RoomPage(List<Room> items, int page, int size, boolean hasNext) { }
    public record History(List<ChatMessage> items, Long nextCursor, boolean hasNext,
            String reservationStatus, boolean canSend) { }
}
