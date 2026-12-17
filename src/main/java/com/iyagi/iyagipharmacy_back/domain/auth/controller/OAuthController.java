package com.iyagi.iyagipharmacy_back.domain.auth.controller;

import com.iyagi.iyagipharmacy_back.domain.auth.service.KakaoOAuthClient;
import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import com.iyagi.iyagipharmacy_back.global.exception.ErrorCode;
import com.iyagi.iyagipharmacy_back.domain.user.repository.SocialAccountRepository;
import com.iyagi.iyagipharmacy_back.domain.auth.service.LoginSessionService;
import org.springframework.http.HttpHeaders;
import com.iyagi.iyagipharmacy_back.domain.auth.dto.SocialIdentity;
import com.iyagi.iyagipharmacy_back.domain.auth.service.NaverOAuthClient;
import com.iyagi.iyagipharmacy_back.domain.auth.service.GoogleOAuthClient;
import jakarta.servlet.http.HttpSession;
import java.net.URI;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/auth/oauth/{provider:kakao|naver|google}")
public class OAuthController {
    static final String STATE_KEY = "social.oauth.attempt.v2";
    private final GoogleOAuthClient google;
    private final NaverOAuthClient naver;
    private final KakaoOAuthClient kakao;
    private final SocialAccountRepository socialAccounts;

    private final LoginSessionService sessions;
    private final SessionCookie cookie;

    public OAuthController(KakaoOAuthClient kakao, NaverOAuthClient naver, GoogleOAuthClient google, SocialAccountRepository socialAccounts,
                           LoginSessionService sessions, SessionCookie cookie) {
        this.sessions = sessions;
        this.cookie = cookie;
        this.socialAccounts = socialAccounts;
        this.kakao = kakao;
        this.naver = naver;
        this.google = google;
    }

    record PendingSignup(String id, SocialIdentity identity) implements java.io.Serializable {}

    record Attempt(String provider, String state, String redirect, AtomicBoolean consumed,
                   AtomicReference<PendingSignup> pending) implements java.io.Serializable {}

    private static String safeRedirect(String target) {
        if (target == null || !target.startsWith("/") || target.startsWith("//")) return "/";
        try {
            URI uri = URI.create(target);
            String path = uri.getPath();
            if (!path.matches("/[a-zA-Z0-9/_-]*") || path.startsWith("//")) return "/";
            return uri.toASCIIString();
        } catch (IllegalArgumentException invalidUri) {
            return "/";
        }
    }

    @GetMapping("/start")
    public ResponseEntity<Void> start(@PathVariable String provider, HttpSession session,
            @RequestParam(required = false) String redirect) {
        socialAccounts.requireReady();
        String state = UUID.randomUUID().toString();
        var location = switch (provider) {
            case "google" -> google.authorizationUri(state);
            case "naver" -> naver.authorizationUri(state);
            case "kakao" -> kakao.authorizationUri(state);
            default -> throw new BusinessException(ErrorCode.INVALID_INPUT);
        };
        // 구버전에서 대기하던 신원도 폐기해 롤백 시 다시 사용되지 않게 한다.
        session.removeAttribute("signup.pending.socialIdentity");
        session.removeAttribute("signup.pending.kakaoUserId");
        session.setAttribute(STATE_KEY, new Attempt(provider, state, safeRedirect(redirect), new AtomicBoolean(), new AtomicReference<>()));
        return ResponseEntity.status(HttpStatus.FOUND).location(location).build();
    }

    @GetMapping("/callback")
    public ResponseEntity<Void> callback(@PathVariable String provider, HttpSession session, @RequestParam(required = false) String state,
            @RequestParam(required = false) String code, @RequestParam(required = false) String error) {
        // 같은 세션에서 시작한 공급자와 state가 일치해야 하며, 동시에 도착한 콜백도 하나만 처리한다.
        var attempt = (Attempt) session.getAttribute(STATE_KEY);
        if (attempt == null || !provider.equals(attempt.provider()) || !attempt.state().equals(state) || !attempt.consumed().compareAndSet(false, true)) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }
        if (error != null || !StringUtils.hasText(code)) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }
        socialAccounts.requireReady();
        String subject = switch (provider) {
            case "google" -> google.fetchSubject(code);
            case "naver" -> naver.fetchSubject(code, state);
            case "kakao" -> Long.toString(kakao.fetchKakaoUserId(code));
            default -> throw new BusinessException(ErrorCode.INVALID_INPUT);
        };

        // 식별자는 공급자 안에서만 고유하므로 공급자와 식별자를 함께 사용해 이약이 회원을 찾는다.
        Optional<Long> linkedUserId = socialAccounts.findUserId(provider, subject);
        String redirect = safeRedirect(attempt.redirect());
        if (linkedUserId.isPresent()) {
            var issued = sessions.loginLinkedMember(linkedUserId.get());
            return ResponseEntity.status(HttpStatus.FOUND).location(URI.create(redirect))
                    .header(HttpHeaders.SET_COOKIE, cookie.create(issued.token(), issued.duration()).toString())
                    .build();
        }

        // 콜백 처리 중 새 인증이 시작되어도 이전 시도가 새 시도의 가입 정보를 덮어쓰지 않는다.
        String signupId = UUID.randomUUID().toString();
        attempt.pending().set(new PendingSignup(signupId, new SocialIdentity(provider, subject)));
        String signupPath = "/signup/social";
        if (!"/".equals(redirect)) {
            signupPath += "?redirect=" + java.net.URLEncoder.encode(redirect, java.nio.charset.StandardCharsets.UTF_8);
        }
        return ResponseEntity.status(HttpStatus.FOUND).location(URI.create(signupPath + "#" + signupId)).build();
    }
}
