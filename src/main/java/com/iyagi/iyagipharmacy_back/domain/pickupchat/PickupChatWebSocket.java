package com.iyagi.iyagipharmacy_back.domain.pickupchat;

import com.iyagi.iyagipharmacy_back.domain.auth.controller.LoginController;
import com.iyagi.iyagipharmacy_back.domain.auth.service.LoginSessionService;
import com.iyagi.iyagipharmacy_back.domain.user.entity.User;
import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import com.iyagi.iyagipharmacy_back.global.exception.ErrorCode;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;
import org.springframework.web.socket.messaging.StompSubProtocolErrorHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;

@Configuration
@EnableWebSocketMessageBroker
public class PickupChatWebSocket implements WebSocketMessageBrokerConfigurer {
    static final String TOPIC = "/topic/pickup-chat/rooms/";
    static final String REQUEST_MEMO_SUFFIX = "/request-memo";
    static final String TOKEN = PickupChatWebSocket.class.getName() + ".token";
    private static final Pattern SUBSCRIBE = Pattern.compile(TOPIC + "([1-9][0-9]{0,18})(?:" + REQUEST_MEMO_SUFFIX + ")?");
    private static final Pattern SEND = Pattern.compile("/app/pickup-chat/rooms/[1-9][0-9]{0,18}/messages");

    private final PickupChatService chat;
    private final LoginSessionService sessions;
    private final String[] origins;
    private final Map<String, String> connectedSessions = new ConcurrentHashMap<>();

    public PickupChatWebSocket(PickupChatService chat, LoginSessionService sessions,
            @Value("${app.cors.allowed-origins:http://localhost:5173}") String origins) {
        this.chat = chat;
        this.sessions = sessions;
        this.origins = Arrays.stream(origins.split(",")).map(String::trim).toArray(String[]::new);
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        registry.addEndpoint("/ws/pickup-chat").setAllowedOrigins(origins).addInterceptors(new HandshakeInterceptor() {
            @Override
            public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
                    WebSocketHandler handler, Map<String, Object> attributes) {
                if (!(request instanceof ServletServerHttpRequest servlet) || request.getPrincipal() == null) {
                    return false;
                }
                var cookies = servlet.getServletRequest().getCookies();
                if (cookies == null) return false;
                for (var cookie : cookies) {
                    if (LoginController.COOKIE_NAME.equals(cookie.getName())) {
                        attributes.put(TOKEN, cookie.getValue());
                        return true;
                    }
                }
                return false;
            }

            @Override
            public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response,
                    WebSocketHandler handler, Exception exception) { }
        });
        registry.setErrorHandler(new StompSubProtocolErrorHandler() {
            @Override
            public Message<byte[]> handleClientMessageProcessingError(Message<byte[]> message, Throwable failure) {
                for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
                    if (cause instanceof BusinessException business) {
                        var headers = StompHeaderAccessor.create(StompCommand.ERROR);
                        headers.setMessage(business.getErrorCode().getMessage());
                        headers.setNativeHeader("error-code", business.getErrorCode().getCode());
                        return MessageBuilder.createMessage(new byte[0], headers.getMessageHeaders());
                    }
                }
                var headers = StompHeaderAccessor.create(StompCommand.ERROR);
                headers.setMessage(ErrorCode.INTERNAL_SERVER_ERROR.getMessage());
                headers.setNativeHeader("error-code", ErrorCode.INTERNAL_SERVER_ERROR.getCode());
                return MessageBuilder.createMessage(new byte[0], headers.getMessageHeaders());
            }
        });
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry registry) {
        registry.setApplicationDestinationPrefixes("/app");
        registry.enableSimpleBroker("/topic");
        registry.setPreservePublishOrder(true);
    }

    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        registration.interceptors(new ChannelInterceptor() {
            @Override
            public Message<?> preSend(Message<?> message, MessageChannel channel) {
                var headers = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
                if (headers == null || headers.getCommand() == null) return message;
                String destination = headers.getDestination();
                switch (headers.getCommand()) {
                    case CONNECT, STOMP -> {
                        String token = headers.getSessionAttributes() == null ? null
                                : (String) headers.getSessionAttributes().remove(TOKEN);
                        User user = sessions.currentUser(token);
                        if (user.getRole() != User.Role.CONSUMER && user.getRole() != User.Role.PHARMACY_STAFF) {
                            throw new BusinessException(ErrorCode.ACCESS_DENIED);
                        }
                        connectedSessions.put(headers.getSessionId(), token);
                    }
                    case SUBSCRIBE -> chat.requireRead(currentUser(headers.getSessionId()), roomId(destination));
                    case SEND -> {
                        currentUser(headers.getSessionId());
                        if (destination == null || !SEND.matcher(destination).matches()) {
                            throw new BusinessException(ErrorCode.ACCESS_DENIED);
                        }
                    }
                    case UNSUBSCRIBE, DISCONNECT -> { }
                    default -> throw new BusinessException(ErrorCode.ACCESS_DENIED);
                }
                return message;
            }
        });
    }

    @Override
    public void configureClientOutboundChannel(ChannelRegistration registration) {
        registration.interceptors(new ChannelInterceptor() {
            @Override
            public Message<?> preSend(Message<?> message, MessageChannel channel) {
                var headers = SimpMessageHeaderAccessor.wrap(message);
                if (headers.getMessageType() != SimpMessageType.MESSAGE) return message;
                try {
                    chat.requireRead(currentUser(headers.getSessionId()), roomId(headers.getDestination()));
                    return message;
                } catch (BusinessException exception) {
                    // 구독이 이미 열린 경우에도 만료 및 담당자 변경을 반영한다.
                    return null;
                }
            }
        });
    }

    @EventListener
    public void disconnected(SessionDisconnectEvent event) {
        connectedSessions.remove(event.getSessionId());
    }

    User currentUser(String sessionId) {
        return sessions.currentUser(sessionId == null ? null : connectedSessions.get(sessionId));
    }

    private static long roomId(String destination) {
        if (destination != null) {
            var match = SUBSCRIBE.matcher(destination);
            if (match.matches()) {
                try {
                    return Long.parseLong(match.group(1));
                } catch (NumberFormatException ignored) {
                    throw new BusinessException(ErrorCode.INVALID_INPUT);
                }
            }
        }
        throw new BusinessException(ErrorCode.ACCESS_DENIED);
    }
}
