package com.iyagi.iyagipharmacy_back.domain.consultation;

import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
public class ConsultationReplyWorker {

    private final ConsultationEventsStreams streams;
    private final TaskExecutor executor;

    public ConsultationReplyWorker(
            ConsultationEventsStreams streams,
            @Qualifier("applicationTaskExecutor") TaskExecutor executor
    ) {
        this.streams = streams;
        this.executor = executor;
    }

    // 어느 상담방에, 어느 질문의 답변을 보내야 하는지 전달한다.
    public record MessageAccepted(long conversationId, long jobId) {}

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onMessageAccepted(MessageAccepted event) {
        // 저장이 커밋된 뒤 별도 스레드에 답변 생성을 맡긴다.
        // 저장이 롤백되면 이 리스너는 실행되지 않는다.
        executor.execute(() -> sendTestReply(event));
    }

    private void sendTestReply(MessageAccepted event) {
        long roomId = event.conversationId();
        long jobId = event.jobId();

        // 한 작업 안에서 순서대로 호출하므로 구독자는 두 조각을 차례로 이어 붙일 수 있다.
        streams.send(roomId, "delta", Map.of(
                "jobId", jobId,
                "text", "질문을 받았어요. "
        ));
        streams.send(roomId, "delta", Map.of(
                "jobId", jobId,
                "text", "상담 답변 전송을 확인하는 테스트 메시지예요."
        ));

        // 이번 단계에는 실제 의약품 조회가 없으므로 결과 카드는 빈 배열로 보낸다.
        streams.send(roomId, "result", Map.of(
                "jobId", jobId,
                "cards", List.of()
        ));
    }
}