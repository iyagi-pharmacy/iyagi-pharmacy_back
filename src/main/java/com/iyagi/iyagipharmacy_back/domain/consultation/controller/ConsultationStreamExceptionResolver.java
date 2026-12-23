package com.iyagi.iyagipharmacy_back.domain.consultation.controller;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.ModelAndView;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class ConsultationStreamExceptionResolver implements HandlerExceptionResolver {

    static final String CLEANUP_ATTRIBUTE =
            ConsultationStreamExceptionResolver.class.getName() + ".cleanup";

    @Override
    public ModelAndView resolveException(
            HttpServletRequest request,
            HttpServletResponse response,
            Object handler,
            Exception exception
    ) {
        // 구독이 열린 요청에만 이 속성이 있다. 일반 API 예외는 그대로 통과한다.
        if (request.getAttribute(CLEANUP_ATTRIBUTE) instanceof Runnable cleanup) {
            request.removeAttribute(CLEANUP_ATTRIBUTE);
            cleanup.run();
        }

        // 기존 Spring 예외 처리기가 상태 코드와 응답을 계속 결정하게 한다.
        return null;
    }
}