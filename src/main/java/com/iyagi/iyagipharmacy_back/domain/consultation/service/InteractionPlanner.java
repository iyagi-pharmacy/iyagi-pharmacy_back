package com.iyagi.iyagipharmacy_back.domain.consultation.service;

import com.iyagi.iyagipharmacy_back.domain.consultation.service.SymptomModel.InteractionEvidenceInput;
import com.iyagi.iyagipharmacy_back.domain.consultation.service.SymptomModel.InteractionPlan;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
final class InteractionPlanner {
    private static final Logger log = LoggerFactory.getLogger(InteractionPlanner.class);
    private final SymptomModel model;
    private final Duration timeout;

    // 상담 작업 풀에 다시 제출하면 모든 작업이 서로 기다릴 수 있다. 지연된 모델 호출도 무한히 쌓지 않는다.
    private final ThreadPoolExecutor calls = new ThreadPoolExecutor(0, 8, 30, TimeUnit.SECONDS,
            new SynchronousQueue<>(), Thread.ofPlatform().daemon().name("dur-model-", 0).factory());

    InteractionPlanner(SymptomModel model, @Value("${app.ai.interaction.timeout:15s}") Duration timeout) {
        this.model = model;
        this.timeout = timeout;
    }

    InteractionPlan plan(String question, InteractionEvidenceInput input) {
        Future<InteractionPlan> call;
        try {
            // 모델 스레드는 응답 후보만 반환한다. 이력 저장과 SSE 전송은 상담 작업에서만 수행한다.
            call = calls.submit(() -> model.interactionPlan(question, input));
        } catch (RejectedExecutionException busy) {
            log.warn("병용 모델 호출 한도 도달");
            return null;
        }
        try {
            return call.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            call.cancel(true);
            Thread.currentThread().interrupt();
        } catch (TimeoutException expired) {
            call.cancel(true);
            log.warn("병용 모델 응답 시간 초과");
        } catch (ExecutionException failure) {
            // 예외 메시지에는 질문이나 외부 응답이 포함될 수 있어 종류만 기록한다.
            log.warn("병용 모델 호출 실패 ({})", failure.getCause().getClass().getSimpleName());
        }
        return null;
    }

    @PreDestroy
    void shutdown() {
        calls.shutdownNow();
    }
}
