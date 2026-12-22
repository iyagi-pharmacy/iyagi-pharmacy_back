package com.iyagi.iyagipharmacy_back.domain.consultation.service;

import com.iyagi.iyagipharmacy_back.domain.consultation.controller.ConsultationEventsStreams;

import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class ConsultationReplyWorkerTests {

    private final SymptomConsultation symptoms = mock(SymptomConsultation.class);

    @BeforeEach
    void prepareAnswer() {
        when(symptoms.answer(eq("질문"), anyList())).thenReturn(SymptomConsultation.Reply.text("답변"));
    }

    // 같은 작업을 두 번 처리해도 처음 저장한 시점에만 done을 보내는지 확인한다.
    @Test
    void sendsDoneOnlyAfterFirstSave() {
        var streams = mock(ConsultationEventsStreams.class);
        var service = mock(ConsultationService.class);
        when(service.markReplyFailed(eq(7L), eq(3L), anyBoolean())).thenReturn(true);

        // 테스트에서는 작업을 즉시 실행해 스레드 대기 없이 전송 횟수를 확인한다.
        var worker = new ConsultationReplyWorker(streams, Runnable::run, service, symptoms, mock(PhotoIdentification.class), mock(InteractionConsultation.class));
        var event = new ConsultationReplyWorker.MessageAccepted(7L, 3L, "질문", 1L, null, null, null);
        var doneData = Map.of("jobId", 3L);

        // 같은 방·같은 질문에 대해 첫 저장은 성공하고 재시도는 중복으로 처리한다.
        when(service.saveFinalReply(eq(7L), eq(3L), anyString(), anyList()))
                .thenReturn(true, false);

        when(service.tryStartReply(7L, 3L)).thenReturn(true, false);

        worker.onMessageAccepted(event);
        var order = inOrder(streams, service);
        order.verify(streams).send(7L, "delta", Map.of("jobId", 3L, "text", "답변"));
        order.verify(streams).send(7L, "result", Map.of("jobId", 3L, "cards", java.util.List.of()));
        order.verify(service).saveFinalReply(7L, 3L, "답변", java.util.List.of());
        order.verify(streams).send(7L, "done", doneData);

        // 재시도 후에도 두 실행을 합친 done 전송 횟수는 한 번이어야 한다.
        worker.onMessageAccepted(event);
        verify(streams, times(1)).send(7L, "done", doneData);
    }

    // 최종 답변 저장이 실패하면 해당 질문의 error를 한 번 보내고 done은 보내지 않는다.
    @Test
    void sendsErrorWithoutDoneWhenFinalSaveFails() {
        var streams = mock(ConsultationEventsStreams.class);
        var service = mock(ConsultationService.class);
        when(service.markReplyFailed(eq(7L), eq(3L), anyBoolean())).thenReturn(true);
        var worker = new ConsultationReplyWorker(streams, Runnable::run, service, symptoms, mock(PhotoIdentification.class), mock(InteractionConsultation.class));
        var event = new ConsultationReplyWorker.MessageAccepted(7L, 3L, "질문", 1L, null, null, null);

        // DB를 실제로 중단하지 않고, 최종 답변을 저장하는 시점에만 실패를 재현한다.
        when(service.saveFinalReply(eq(7L), eq(3L), anyString(), anyList()))
                .thenThrow(new DataAccessResourceFailureException("테스트용 저장 실패"));

        when(service.tryStartReply(7L, 3L)).thenReturn(true);

        worker.onMessageAccepted(event);

        // 클라이언트가 실패한 질문을 찾을 수 있도록 jobId와 명세의 오류 코드를 함께 보낸다.
        verify(streams, times(1)).send(7L, "error", Map.of(
                "jobId", 3L,
                "code", "AI_JOB_FAILED",
                "message", "요청을 처리하지 못했습니다."
        ));

        // 저장하지 못한 답변을 화면에서 완료로 표시하면 안 된다.
        verify(streams, never()).send(7L, "done", Map.of("jobId", 3L));
    }

    // error로 종료된 작업이 다시 전달돼도 같은 jobId에 done이 뒤따르지 않는지 확인한다.
    @Test
    void doesNotSendDoneWhenFailedJobIsDeliveredAgain() {
        var streams = mock(ConsultationEventsStreams.class);
        var service = mock(ConsultationService.class);
        when(service.markReplyFailed(eq(7L), eq(3L), anyBoolean())).thenReturn(true);
        var worker = new ConsultationReplyWorker(streams, Runnable::run, service, symptoms, mock(PhotoIdentification.class), mock(InteractionConsultation.class));
        var event = new ConsultationReplyWorker.MessageAccepted(7L, 3L, "질문", 1L, null, null, null);

        // 첫 저장은 실패한다. 워커가 다시 저장을 시도한다면 이번에는 성공하도록 설정한다.
        when(service.saveFinalReply(eq(7L), eq(3L), anyString(), anyList()))
                .thenThrow(new DataAccessResourceFailureException("테스트용 저장 실패"))
                .thenReturn(true);

        when(service.tryStartReply(7L, 3L)).thenReturn(true, false);

        // 새 질문 두 건이 아니라, 같은 방의 같은 작업을 두 번 전달한다.
        worker.onMessageAccepted(event);
        worker.onMessageAccepted(event);

        verify(streams, times(1)).send(7L, "error", Map.of(
                "jobId", 3L,
                "code", "AI_JOB_FAILED",
                "message", "요청을 처리하지 못했습니다."
        ));
        verify(service, times(1)).saveFinalReply(eq(7L), eq(3L), anyString(), anyList());
        verify(streams, never()).send(7L, "done", Map.of("jobId", 3L));
    }

    @Test
    void recordsExecutorRejectionWithoutStartingTheJob() {
        var streams = mock(ConsultationEventsStreams.class);
        var service = mock(ConsultationService.class);
        when(service.markReplyFailed(7L, 3L, false)).thenReturn(true);
        var worker = new ConsultationReplyWorker(streams, task -> {
            throw new org.springframework.core.task.TaskRejectedException("작업 대기열 포화");
        }, service, symptoms, mock(PhotoIdentification.class), mock(InteractionConsultation.class));

        worker.onMessageAccepted(new ConsultationReplyWorker.MessageAccepted(7L, 3L, "질문", 1L, null, null, null));
        var order = inOrder(service, streams);
        order.verify(service).markReplyFailed(7L, 3L, false);
        order.verify(streams).send(7L, "error", Map.of("jobId", 3L,
                "code", "AI_JOB_FAILED", "message", "요청을 처리하지 못했습니다."));
        verifyNoMoreInteractions(streams);
    }

    // 작업 시작 확인에서 DB 예외가 발생하면 error만 보내고 답변 저장은 시도하지 않는다.
    @Test
    void sendsOnlyErrorWhenStartingReplyFails() {
        var streams = mock(ConsultationEventsStreams.class);
        var service = mock(ConsultationService.class);
        when(service.markReplyFailed(eq(7L), eq(3L), anyBoolean())).thenReturn(true);
        var worker = new ConsultationReplyWorker(streams, Runnable::run, service, symptoms, mock(PhotoIdentification.class), mock(InteractionConsultation.class));
        var event = new ConsultationReplyWorker.MessageAccepted(7L, 3L, "질문", 1L, null, null, null);

        when(service.tryStartReply(7L, 3L))
                .thenThrow(new DataAccessResourceFailureException("작업 시작 확인 실패"));

        worker.onMessageAccepted(event);

        verify(streams).send(7L, "error", Map.of(
                "jobId", 3L,
                "code", "AI_JOB_FAILED",
                "message", "요청을 처리하지 못했습니다."
        ));

        // 시작 단계에서 실패했으므로 delta, result, done도 전송되지 않아야 한다.
        verifyNoMoreInteractions(streams);
        verify(service, never()).saveFinalReply(eq(7L), eq(3L), anyString(), anyList());
    }
}