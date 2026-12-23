package com.iyagi.iyagipharmacy_back.domain.drug.service;

import com.iyagi.iyagipharmacy_back.domain.drug.dto.InteractionResult;
import com.iyagi.iyagipharmacy_back.domain.drug.dto.InteractionResult.Result;
import com.iyagi.iyagipharmacy_back.domain.drug.dto.InteractionResult.Source;
import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import com.iyagi.iyagipharmacy_back.global.exception.ErrorCode;
import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class InteractionService {
    private static final Logger log = LoggerFactory.getLogger(InteractionService.class);
    private final JdbcTemplate jdbc;

    public InteractionService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public static List<Long> orderedIds(List<?> productIds) {
        if (productIds == null || productIds.size() != 2) throw new BusinessException(ErrorCode.INVALID_INPUT);
        long first = productId(productIds.getFirst());
        long second = productId(productIds.getLast());
        if (first == second) throw new BusinessException(ErrorCode.INVALID_INPUT);
        return List.of(Math.min(first, second), Math.max(first, second));
    }

    public InteractionResult check(List<?> productIds) {
        var ids = orderedIds(productIds);
        long low = ids.getFirst();
        long high = ids.getLast();
        try {
            if (jdbc.queryForObject("SELECT COUNT(*) FROM drug_products WHERE id IN (?, ?)",
                    Integer.class, low, high) != 2) {
                throw new BusinessException(ErrorCode.INVALID_INPUT);
            }
            // 한 SQL에서 동일한 동기화 시점의 적재 범위와 규칙을 확인한다.
            return jdbc.query("""
                    SELECT s.source_name, s.source_url, s.data_as_of, r.rule_code, r.reason
                    FROM dur_sync s
                    JOIN dur_products a ON a.sync_id=s.id AND a.product_id=?
                    JOIN dur_products b ON b.sync_id=s.id AND b.product_id=?
                    LEFT JOIN dur_interactions r ON r.first_drug_id=a.product_id AND r.second_drug_id=b.product_id
                    WHERE s.id=1 AND s.status='READY' AND s.data_as_of IS NOT NULL
                    ORDER BY r.rule_code, r.dur_seq_low, r.dur_seq_high
                    """, rs -> {
                if (!rs.next()) return InteractionResult.undetermined();
                var source = new Source(rs.getString("source_name"), rs.getString("source_url"));
                if (source.name().isBlank() || source.url().isBlank()) return InteractionResult.undetermined();
                var date = rs.getObject("data_as_of", LocalDate.class);
                if (rs.getString("rule_code") == null) {
                    return new InteractionResult(Result.NO_RULE_FOUND,
                            "조회 범위 내 병용금기 규칙을 찾지 못했습니다. 함께 복용해도 안전하다는 뜻은 아닙니다.",
                            List.of(source), date);
                }
                var reasons = new LinkedHashSet<String>();
                do {
                    String reason = rs.getString("reason");
                    if (reason == null || reason.isBlank()) {
                        return new InteractionResult(Result.UNDETERMINED,
                                "두 품목에 병용금기 기록이 있지만 사유가 누락되어 적용 조건을 확인할 수 없습니다. 복용 전 약사에게 확인해 주세요.",
                                List.of(source), date);
                    }
                    reasons.add(reason);
                } while (rs.next());
                return new InteractionResult(Result.RULE_MATCHED, String.join("\n", reasons), List.of(source), date);
            }, low, high);
        } catch (DataAccessException failure) {
            log.warn("DUR 데이터 조회 실패 ({})", failure.getClass().getSimpleName());
            return InteractionResult.undetermined();
        }
    }

    // 실수형 JSON 값이 정수 ID로 잘려 다른 품목이 선택되는 것을 방지한다.
    private static long productId(Object value) {
        if ((value instanceof Integer || value instanceof Long) && ((Number) value).longValue() > 0) {
            return ((Number) value).longValue();
        }
        throw new BusinessException(ErrorCode.INVALID_INPUT);
    }
}
