package com.iyagi.iyagipharmacy_back.domain.auth.dto;

import java.io.Serializable;

/** 공급자가 인증한 식별자를 서버 세션과 계정 연결에 사용한다. */
public record SocialIdentity(String provider, String subject) implements Serializable {}
