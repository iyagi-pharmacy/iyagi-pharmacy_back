package com.iyagi.iyagipharmacy_back.domain.consultation.controller;

import com.iyagi.iyagipharmacy_back.domain.consultation.dto.ConsultationCreateRequest;
import com.iyagi.iyagipharmacy_back.domain.consultation.dto.ConsultationCreateResponse;
import com.iyagi.iyagipharmacy_back.domain.consultation.dto.ConsultationMessageRequest;
import com.iyagi.iyagipharmacy_back.domain.consultation.dto.ConsultationMessageResponse;
import com.iyagi.iyagipharmacy_back.domain.consultation.dto.ConversationDetailResponse;
import com.iyagi.iyagipharmacy_back.domain.consultation.dto.ConversationListResponse;
import com.iyagi.iyagipharmacy_back.domain.consultation.service.ConsultationService;

import java.io.IOException;
import com.iyagi.iyagipharmacy_back.domain.user.entity.User;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.security.core.annotation.AuthenticationPrincipal;

@RestController
@RequestMapping("/api/v1/ai/conversations")
public class ConsultationController {

    private final ConsultationService consultationService;
    private final ConsultationEventsStreams eventsStreams;

    public ConsultationController(
            ConsultationService consultationService,
            ConsultationEventsStreams eventsStreams) {
        this.consultationService = consultationService;
        this.eventsStreams = eventsStreams;
    }

    // 상담 생성
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ConsultationCreateResponse create(
            @AuthenticationPrincipal User user,
            @Valid @RequestBody ConsultationCreateRequest request
    ) {
        long id = consultationService.create(user.getId(), request.mode().name());
        return new ConsultationCreateResponse(id);
    }

    // 상담 조회
    @GetMapping
    public ConversationListResponse list(
            @AuthenticationPrincipal User user,
            @RequestParam(name = "cursor", required = false) String cursor
    ) {
        return consultationService.list(user.getId(), cursor);
    }

    // 상담 상세 조회
    @GetMapping("/{id}")
    public ConversationDetailResponse detail(
            @AuthenticationPrincipal User user,
            @PathVariable("id") long conversationId
    ) {
        // 상담방 ID는 URL에서, 소유권 검사에 사용할 사용자 ID는 로그인 세션에서 가져온다.
        return consultationService.detail(user.getId(), conversationId);
    }

    public record Title(@NotBlank @Size(max = 50) String title) {}

    @PatchMapping("/{id}/title")
    public Title rename(@AuthenticationPrincipal User user, @PathVariable("id") long conversationId,
                        @Valid @RequestBody Title request) {
        String title = request.title().strip();
        consultationService.rename(user.getId(), conversationId, title);
        return new Title(title);
    }

    // 메시지 접수
    @PostMapping("/{id}/messages")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ConsultationMessageResponse acceptMessage(
            @AuthenticationPrincipal User user,
            @PathVariable("id") long conversationId,
            @Valid @RequestBody ConsultationMessageRequest request
    ) {
        // 서비스가 소유권 확인과 저장을 마치면 202와 접수 결과를 반환한다.
        return consultationService.acceptMessage(user.getId(), conversationId, request);
    }

    @GetMapping(value = "/{id}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter subscribe(
            @AuthenticationPrincipal User user,
            @PathVariable("id") long conversationId,
            HttpServletRequest request
    ) throws IOException {
        consultationService.requireOwner(user.getId(), conversationId);

        SseEmitter emitter = eventsStreams.open(conversationId);

        // 반환 직후 MVC가 첫 주석을 쓰다가 실패해도, 바로 이 연결을 찾아 지울 수 있다.
        request.setAttribute(
                ConsultationStreamExceptionResolver.CLEANUP_ATTRIBUTE,
                (Runnable) () -> eventsStreams.remove(conversationId, emitter)
        );

        return emitter;
    }
}
