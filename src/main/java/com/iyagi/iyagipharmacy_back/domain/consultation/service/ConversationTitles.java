package com.iyagi.iyagipharmacy_back.domain.consultation.service;

import com.iyagi.iyagipharmacy_back.domain.consultation.controller.ConsultationEventsStreams;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
class ConversationTitles {
    record Request(long roomId, String question, String answer, boolean photo, boolean selected, List<String> candidates) {}

    private final JdbcTemplate db;
    private final TitleModel model;
    private final TaskExecutor executor;
    private final ConsultationEventsStreams streams;

    ConversationTitles(JdbcTemplate db, TitleModel model, @Qualifier("applicationTaskExecutor") TaskExecutor executor,
                       ConsultationEventsStreams streams) {
        this.db = db;
        this.model = model;
        this.executor = executor;
        this.streams = streams;
    }

    // 답변 저장 후 별도 작업으로 실행해 제목 생성 지연이나 실패가 답변에 영향을 주지 않게 한다.
    @TransactionalEventListener
    public void schedule(Request request) {
        executor.execute(() -> generate(request));
    }

    void generate(Request request) {
        String condition = request.selected() ? "(title_source IS NULL OR title_source = 'PHOTO')" : "title_source IS NULL";
        if (db.queryForObject("SELECT COUNT(*) FROM ai_conversations WHERE id = ? AND " + condition,
                Integer.class, request.roomId()) == 0) return;
        String title;
        try {
            title = model.generate(request);
        } catch (RuntimeException unavailable) {
            title = null;
        }
        if (title == null || title.isBlank() || title.length() > 50 || title.matches("(?s).*[\\r\\n<>].*")) {
            title = request.selected() ? "선택한 약의 정보와 주의사항" : request.photo() ? "사진으로 약 식별" : "증상과 의약품 상담";
        }
        // 모델 호출 중 이름 변경이나 후보 선택이 먼저 끝날 수 있어 저장 시점에 다시 검사한다.
        String source = request.photo() && !request.selected() ? "PHOTO" : "AUTO";
        int changed = db.update("UPDATE ai_conversations SET title = ?, title_source = ?, updated_at = updated_at "
                + "WHERE id = ? AND " + condition, title.strip(), source, request.roomId());
        if (changed == 1) streams.send(request.roomId(), "title", Map.of("conversationId", request.roomId()));
    }
}
