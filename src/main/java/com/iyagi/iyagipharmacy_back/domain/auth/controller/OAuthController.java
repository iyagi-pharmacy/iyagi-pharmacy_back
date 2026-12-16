package com.iyagi.iyagipharmacy_back.domain.auth.controller;

import com.iyagi.iyagipharmacy_back.domain.auth.service.KakaoOAuthClient;
import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import com.iyagi.iyagipharmacy_back.global.exception.ErrorCode;
import jakarta.servlet.http.HttpSession;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/auth/oauth/kakao")
public class OAuthController {
    private static final String STATE_KEY = "kakao.oauth.state";
    private final KakaoOAuthClient kakao;

    public OAuthController(KakaoOAuthClient kakao) {
        this.kakao = kakao;
    }

    private record Attempt(String state, AtomicBoolean consumed) implements java.io.Serializable {}

    @GetMapping("/start")
    public ResponseEntity<Void> start(HttpSession session) {
        String state = UUID.randomUUID().toString();
        var location = kakao.authorizationUri(state);
        session.setAttribute(STATE_KEY, new Attempt(state, new AtomicBoolean()));
        return ResponseEntity.status(HttpStatus.FOUND).location(location).build();
    }

    @GetMapping("/callback")
    public ResponseEntity<Void> callback(HttpSession session, @RequestParam(required = false) String state,
            @RequestParam(required = false) String code, @RequestParam(required = false) String error) {
        var attempt = (Attempt) session.getAttribute(STATE_KEY);
        if (attempt == null || !attempt.state().equals(state) || !attempt.consumed().compareAndSet(false, true)) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }
        if (error != null || !StringUtils.hasText(code)) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }
        kakao.fetchKakaoUserId(code);
        return ResponseEntity.noContent().build();
    }
}
