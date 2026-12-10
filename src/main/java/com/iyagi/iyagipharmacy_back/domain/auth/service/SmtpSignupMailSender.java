package com.iyagi.iyagipharmacy_back.domain.auth.service;

import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import com.iyagi.iyagipharmacy_back.global.exception.ErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.stereotype.Service;

/** 프로젝트 발신 계정으로 가입 인증코드 메일을 보낸다. */
@Service
class SmtpSignupMailSender implements SignupMailSender {

    private static final Logger log = LoggerFactory.getLogger(SmtpSignupMailSender.class);
    private final JavaMailSenderImpl sender = new JavaMailSenderImpl();

    SmtpSignupMailSender(@Value("${app.mail.host}") String host, @Value("${app.mail.port}") int port,
                         @Value("${app.mail.username}") String username, @Value("${app.mail.password}") String password) {
        sender.setHost(host);
        sender.setPort(port);
        sender.setUsername(username.strip());
        // Gmail에서 앱 비밀번호를 복사할 때 그룹 사이에 붙는 공백을 제거한다.
        sender.setPassword(password.replaceAll("\\s+", ""));
        sender.setDefaultEncoding("UTF-8");
        var properties = sender.getJavaMailProperties();
        properties.setProperty("mail.smtp.auth", "true");
        properties.setProperty("mail.smtp.starttls.enable", "true");
        properties.setProperty("mail.smtp.starttls.required", "true");
        properties.setProperty("mail.smtp.ssl.checkserveridentity", "true");
        properties.setProperty("mail.smtp.connectiontimeout", "8000");
        properties.setProperty("mail.smtp.timeout", "8000");
        properties.setProperty("mail.smtp.writetimeout", "8000");
    }

    /** 발신 정보와 인증코드는 로그나 응답에 담지 않는다. */
    @Override
    public void sendCode(String recipient, String code) {
        if (sender.getUsername().isBlank() || sender.getPassword().isBlank()) {
            throw new BusinessException(ErrorCode.EMAIL_DELIVERY_UNAVAILABLE);
        }
        var message = new SimpleMailMessage();
        message.setFrom(sender.getUsername());
        message.setTo(recipient);
        message.setSubject("[이약이] 회원가입 이메일 인증코드");
        message.setText("이약이 회원가입 인증코드는 " + code + "입니다.\n"
                + "본인이 요청하지 않았다면 이 메일을 무시해 주세요.");
        try {
            sender.send(message);
        } catch (MailException exception) {
            log.warn("회원가입 인증 메일 발송 실패 ({})", exception.getClass().getSimpleName());
            throw new BusinessException(ErrorCode.EMAIL_DELIVERY_UNAVAILABLE);
        }
    }
}
