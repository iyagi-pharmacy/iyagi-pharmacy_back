package com.iyagi.iyagipharmacy_back.domain.auth.service;

/** 이메일 인증 코드를 발송한다. 통합 테스트에서는 가짜 발송기로 교체할 수 있다. */
public interface SignupMailSender {

    void sendCode(String recipient, String code);
}
