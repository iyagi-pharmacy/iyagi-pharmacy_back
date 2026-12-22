package com.iyagi.iyagipharmacy_back.domain.consultation.service;

import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import com.iyagi.iyagipharmacy_back.global.exception.ErrorCode;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
class PhotoSelection {
    record Selected(long productId, String name, long resultMessageId) {}

    private final JdbcTemplate db;

    PhotoSelection(JdbcTemplate db) {
        this.db = db;
    }

    // 상담방 행 잠금 안에서 호출한다. 응답이 도착한 순서가 아니라 사진을 보낸 순서가 기준이다.
    Selected resolve(List<Map<String, Object>> history, Long requested) {
        Long jobId = null;
        Long selected = null;
        Map<String, Object> result = null;
        for (var entry : history) {
            if ("USER".equals(entry.get("role")) && "PHOTO".equals(entry.get("mode"))) {
                if (entry.get("fileId") != null) {
                    jobId = number(entry.get("jobId"));
                    selected = null;
                    result = null;
                } else if (entry.get("selectedProductId") != null) {
                    selected = number(entry.get("selectedProductId"));
                }
            } else if (jobId != null && "ASSISTANT".equals(entry.get("role"))
                    && jobId.equals(number(entry.get("jobId")))) {
                result = entry;
            }
        }
        Long id = requested != null ? requested : selected;
        // 업로드가 아닌 이 방에 저장된 사진 질문을 기준으로 후속 질문을 허용한다.
        if (jobId == null) throw new BusinessException(ErrorCode.INVALID_INPUT);
        if (id == null) return null;
        if (result == null || !(result.get("results") instanceof List<?> cards)
                || cards.stream().noneMatch(card -> card instanceof Map<?, ?> data
                        && id.equals(number(data.get("productId"))))) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }
        String name = db.queryForList("SELECT name FROM drug_products WHERE id=?", String.class, id)
                .stream().findFirst().orElseThrow(() -> new BusinessException(ErrorCode.INVALID_INPUT));
        return new Selected(id, name, number(result.get("messageId")));
    }

    static Long number(Object value) {
        return value instanceof Number n ? n.longValue() : null;
    }
}
