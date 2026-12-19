package com.iyagi.iyagipharmacy_back.domain.consultation.controller;

import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.*;

@Component
public class ConsultationEventsStreams {
    // 같은 방을 여러 탭에서 열 수 있으므로 방 하나에 연결 여러 개를 보관한다.
    private final Map<Long, Set<SseEmitter>> streamsByConversation = new HashMap<>();

    public SseEmitter open(long conversationId) throws IOException {
        SseEmitter emitter = new SseEmitter();

        // 종료 알림이 여러 번 와도 해당 연결 하나만 제거한다.
        Runnable cleanup = () -> remove(conversationId, emitter);
        emitter.onCompletion(cleanup);
        emitter.onTimeout(cleanup);
        emitter.onError(error -> cleanup.run());

        // 첫 주석을 준비한 뒤, 이후 답변을 받을 연결로 등록한다.
        emitter.send(SseEmitter.event().comment("connected"));

        // 구독과 종료가 동시에 일어나도 같은 방의 연결 목록이 꼬이지 않도록 보호한다.
        synchronized (this) {
            streamsByConversation
                    .computeIfAbsent(conversationId, id -> new HashSet<>())
                    .add(emitter);
        }

        return emitter;
    }

    // 전송할 때 사용할 연결 목록을 복사한다.
    // 실제 네트워크 전송 중에는 잠금을 잡지 않는다.
    synchronized List<SseEmitter> subscribers(long conversationId) {
        return List.copyOf(streamsByConversation.getOrDefault(conversationId, Set.of()));
    }

    // 한 상담방의 모든 구독자에게 같은 SSE 이벤트를 전송한다.
    public void send(long conversationId, String eventName, Object data) {
        // 같은 이벤트를 여러 탭에서 받더라도 이벤트 ID는 동일해야 한다.
        String eventId = UUID.randomUUID().toString();

        for (SseEmitter emitter : subscribers(conversationId)) {
            try {
                emitter.send(SseEmitter.event()
                        .id(eventId)
                        .name(eventName)
                        .data(data, org.springframework.http.MediaType.APPLICATION_JSON));
            } catch (IOException | IllegalStateException e) {
                // 한 탭이 닫혀도 같은 방의 다른 탭에는 계속 전송한다.
                remove(conversationId, emitter);
            }
        }
    }

    // 같은 방의 다른 탭이나 재접속으로 생긴 새 연결을 유지한다.
    synchronized void remove(long conversationId, SseEmitter emitter) {
        Set<SseEmitter> streams = streamsByConversation.get(conversationId);
        if(streams == null) {
            return;
        }

        streams.remove(emitter);
        if(streams.isEmpty()) {
            streamsByConversation.remove(conversationId);
        }
    }
}
