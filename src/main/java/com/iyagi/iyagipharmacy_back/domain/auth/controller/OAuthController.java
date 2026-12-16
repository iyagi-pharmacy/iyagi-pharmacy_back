package com.iyagi.iyagipharmacy_back.domain.auth.controller;

import com.iyagi.iyagipharmacy_back.domain.auth.service.KakaoOAuthClient;
import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import com.iyagi.iyagipharmacy_back.global.exception.ErrorCode;
import com.iyagi.iyagipharmacy_back.domain.user.repository.SocialAccountRepository;
import com.iyagi.iyagipharmacy_back.domain.auth.service.LoginSessionService;
import org.springframework.http.HttpHeaders;
import jakarta.servlet.http.HttpSession;
import java.net.URI;
import java.util.Optional;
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
    static final String PENDING_KAKAO_ID = "signup.pending.kakaoUserId";
    private static final URI SIGNUP_LOCATION = URI.create("/signup");
    private final KakaoOAuthClient kakao;
    private final SocialAccountRepository socialAccounts;

    private final LoginSessionService sessions;
    private final SessionCookie cookie;

    public OAuthController(KakaoOAuthClient kakao, SocialAccountRepository socialAccounts,
                           LoginSessionService sessions, SessionCookie cookie) {
        this.sessions = sessions;
        this.cookie = cookie;
        this.socialAccounts = socialAccounts;
        this.kakao = kakao;
    }

    private record Attempt(String state, AtomicBoolean consumed) implements java.io.Serializable {}

    @GetMapping("/start")
    public ResponseEntity<Void> start(HttpSession session) {
        String state = UUID.randomUUID().toString();
        var location = kakao.authorizationUri(state);
        session.removeAttribute(PENDING_KAKAO_ID);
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
        long kakaoUserId = kakao.fetchKakaoUserId(code);

        Optional<Long> linkedUserId = socialAccounts.findUserId("kakao", Long.toString(kakaoUserId));
        if (linkedUserId.isPresent()) {
            var issued = sessions.loginLinkedMember(linkedUserId.get());
            return ResponseEntity.status(HttpStatus.FOUND).location(URI.create("/"))
                    .header(HttpHeaders.SET_COOKIE, cookie.create(issued.token(), issued.duration()).toString())
                    .build();
        }

        session.setAttribute(PENDING_KAKAO_ID, kakaoUserId);
        return ResponseEntity.status(HttpStatus.FOUND).location(SIGNUP_LOCATION).build();
    }
}
