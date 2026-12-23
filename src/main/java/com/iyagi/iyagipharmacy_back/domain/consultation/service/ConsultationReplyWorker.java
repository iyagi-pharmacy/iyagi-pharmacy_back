package com.iyagi.iyagipharmacy_back.domain.consultation.service;

import com.iyagi.iyagipharmacy_back.domain.consultation.controller.ConsultationEventsStreams;

import com.iyagi.iyagipharmacy_back.domain.consultation.dto.ConsultationCard;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.task.TaskRejectedException;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
public class ConsultationReplyWorker {

    static final String FAILURE_CODE = "AI_JOB_FAILED";
    private static final Logger log = LoggerFactory.getLogger(ConsultationReplyWorker.class);

    private final ConsultationEventsStreams streams;
    private final TaskExecutor executor;
    private final ConsultationService consultationService;
    private final SymptomConsultation symptoms;
    private final PhotoIdentification photos;
    private final InteractionConsultation interactions;

    public ConsultationReplyWorker(
            ConsultationEventsStreams streams,
            @Qualifier("applicationTaskExecutor") TaskExecutor executor,
            ConsultationService consultationService,
            SymptomConsultation symptoms,
            PhotoIdentification photos,
            InteractionConsultation interactions
    ) {
        this.streams = streams;
        this.executor = executor;
        this.symptoms = symptoms;
        this.photos = photos;
        this.interactions = interactions;
        this.consultationService = consultationService;
    }

    // 어느 상담방에, 어느 질문의 답변을 보내야 하는지 전달한다.
    public record MessageAccepted(long conversationId, long jobId, String question, long userId, Long fileId,
                                  PhotoSelection.Selected selected, InteractionConsultation.Context interaction) {
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onMessageAccepted(MessageAccepted event) {
        // 저장이 커밋된 뒤 별도 스레드에 답변 생성을 맡긴다.
        // 저장이 롤백되면 이 리스너는 실행되지 않는다.
        try {
            executor.execute(() -> sendReply(event));
        } catch (TaskRejectedException rejected) {
            reportFailure(event, false, rejected);
        }
    }

    private void sendReply(MessageAccepted event) {
        long roomId = event.conversationId();
        long jobId = event.jobId();
        boolean saved = false;
        boolean claimed = false;

        try {
            // 이미 처리한 질문이면 delta, result, done, error 모두 다시 보내지 않는다.
            if (!consultationService.tryStartReply(roomId, jobId)) {
                return;
            }

            claimed = true;
            boolean photo = event.fileId() != null;
            SymptomConsultation.Reply reply;
            if (photo) {
                var result = photos.identify(event.userId(), event.fileId());
                reply = photoReply(result);
                // 후보 선택 전에 저장을 확정하고, 제목 생성 여부를 판단할 수 있도록 판독 상태도 전달한다.
                saved = consultationService.saveFinalReply(roomId, jobId, String.join("", reply.chunks()), reply.cards(), result.status());
                if (!saved) return;
            } else if (event.interaction() != null) {
                reply = interactions.answer(event.question(), event.interaction());
                // 재접속 직후에도 result와 같은 판정을 읽을 수 있도록 먼저 커밋한다.
                saved = consultationService.saveFinalReply(roomId, jobId, String.join("", reply.chunks()), reply.cards());
                if (!saved) return;
            } else {
                reply = event.selected() != null
                        ? symptoms.answerSelected(event.question(), event.selected())
                        : symptoms.answer(event.question(), consultationService.historyBefore(roomId, jobId));
            }
            for (String chunk : reply.chunks()) {
                streams.send(roomId, "delta", Map.of("jobId", jobId, "text", chunk));
            }
            streams.send(roomId, "result", Map.of("jobId", jobId, "cards", reply.cards()));

            // 이미 일부 텍스트를 전송했더라도 최종 답변 저장까지 성공해야 완료로 처리한다.
            if (!saved) {
                saved = consultationService.saveFinalReply(roomId, jobId, String.join("", reply.chunks()), reply.cards());
            }
        } catch (RuntimeException e) {
            reportFailure(event, claimed, e);
            return;
        }

        // 처음 저장한 답변만 커밋 후 done을 보낸다.
        // done 전송을 try 밖에 두어, 전송 중 예외가 나도 같은 실행에서 error를 뒤이어 보내지 않는다.
        if (saved) {
            streams.send(roomId, "done", Map.of("jobId", jobId));
        }
    }

    private SymptomConsultation.Reply photoReply(PhotoIdentification.Result result) {
        var cards = result.cards().stream().map(candidate -> {
            var source = candidate.sources().getFirst();
            var description = candidate.matchedClues().stream().map(ConsultationCard.Clue::value)
                    .collect(java.util.stream.Collectors.joining(" · "));
            return new ConsultationCard(candidate.productId(), candidate.name(), description, source.name(), source.url(),
                    null, null, null, candidate.name(), candidate.type(), candidate.matchedClues(), candidate.sources(),
                    null, null, null, null, null, candidate.pillImageUrl());
        }).toList();
        return new SymptomConsultation.Reply(symptoms.photoDescriptions(result), cards);
    }

    private void reportFailure(MessageAccepted event, boolean claimed, RuntimeException failure) {
        // 질문 원문이나 외부 서비스 응답 대신 작업 식별자와 예외 종류만 기록한다.
        log.warn("상담 작업 실패 roomId={} jobId={} exception={}", event.conversationId(),
                event.jobId(), failure.getClass().getSimpleName());
        try {
            if (!consultationService.markReplyFailed(event.conversationId(), event.jobId(), claimed)) {
                return;
            }
        } catch (RuntimeException persistenceFailure) {
            // DB 장애 중에도 이미 연결된 사용자는 실패를 전달받아야 한다.
            log.warn("상담 실패 상태 저장 불가 roomId={} jobId={} exception={}", event.conversationId(),
                    event.jobId(), persistenceFailure.getClass().getSimpleName());
        }
        streams.send(event.conversationId(), "error", Map.of(
                "jobId", event.jobId(), "code", FAILURE_CODE, "message", "요청을 처리하지 못했습니다."));
    }
}
