package com.iyagi.iyagipharmacy_back.domain.auth.controller;

import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

@Component
public class SessionCookie {
    private final boolean secureCookie;
    private final String sameSite;

    public SessionCookie(@Value("${app.auth.cookie-secure:false}") boolean secureCookie,
                         @Value("${app.auth.same-site:Lax}") String sameSite) {
        if ("None".equalsIgnoreCase(sameSite) && !secureCookie) {
            throw new IllegalArgumentException("SameSite=None requires AUTH_COOKIE_SECURE=true");
        }
        this.secureCookie = secureCookie;
        this.sameSite = sameSite;
    }

    public ResponseCookie create(String value, Duration maxAge) {
        return ResponseCookie.from(LoginController.COOKIE_NAME, value).httpOnly(true).secure(secureCookie)
                .sameSite(sameSite).path("/").maxAge(maxAge).build();
    }
}
