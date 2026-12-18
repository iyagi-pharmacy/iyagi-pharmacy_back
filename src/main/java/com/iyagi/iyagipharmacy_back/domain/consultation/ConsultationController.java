package com.iyagi.iyagipharmacy_back.domain.consultation;

import com.iyagi.iyagipharmacy_back.domain.user.entity.User;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.PathVariable;

@RestController
@RequestMapping("/api/v1/ai/conversations")
public class ConsultationController {

    private final ConsultationService consultationService;

    public ConsultationController(ConsultationService consultationService) {
        this.consultationService = consultationService;
    }

    // 상담 생성
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public CreateResponse create(
            @AuthenticationPrincipal User user,
            @Valid @RequestBody CreateRequest request
    ) {
        long id = consultationService.create(user.getId(), request.mode().name());
        return new CreateResponse(id);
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

    public enum Mode {
        SYMPTOM
    }

    public record CreateRequest(@NotNull Mode mode) {}

    public record CreateResponse(long conversationId) {}
}