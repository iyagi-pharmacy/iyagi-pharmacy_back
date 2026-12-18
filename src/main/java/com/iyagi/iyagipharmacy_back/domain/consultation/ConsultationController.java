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

    public enum Mode {
        SYMPTOM
    }

    public record CreateRequest(@NotNull Mode mode) {}

    public record CreateResponse(long conversationId) {}
}