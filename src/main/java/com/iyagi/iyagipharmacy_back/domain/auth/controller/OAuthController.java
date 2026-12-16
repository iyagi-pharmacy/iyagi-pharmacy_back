package com.iyagi.iyagipharmacy_back.domain.auth.controller;

import com.iyagi.iyagipharmacy_back.domain.auth.service.KakaoOAuthClient;
import jakarta.servlet.http.HttpSession;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/auth/oauth/kakao")
public class OAuthController {
    private static final String STATE_KEY = "kakao.oauth.state";
    private final KakaoOAuthClient kakao;

    public OAuthController(KakaoOAuthClient kakao) {
        this.kakao = kakao;
    }


    @GetMapping("/start")
    public ResponseEntity<Void> start(HttpSession session) {
        String state = UUID.randomUUID().toString();
        var location = kakao.authorizationUri(state);
        session.setAttribute(STATE_KEY, state);
        return ResponseEntity.status(HttpStatus.FOUND).location(location).build();
    }
}
