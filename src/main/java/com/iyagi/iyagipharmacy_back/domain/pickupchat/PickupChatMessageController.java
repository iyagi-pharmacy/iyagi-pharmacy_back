package com.iyagi.iyagipharmacy_back.domain.pickupchat;

import com.iyagi.iyagipharmacy_back.domain.reservation.PickupStaffReservationService.RequestMemoChanged;
import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import com.iyagi.iyagipharmacy_back.global.exception.ErrorCode;
import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.MessageExceptionHandler;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.messaging.MessageChannel;
import org.springframework.stereotype.Controller;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Controller
public class PickupChatMessageController {
    private final PickupChatService chat;
    private final PickupChatWebSocket socket;
    private final SimpMessagingTemplate broker;
    private final MessageChannel outbound;

    public PickupChatMessageController(PickupChatService chat, PickupChatWebSocket socket,
            SimpMessagingTemplate broker, @Qualifier("clientOutboundChannel") MessageChannel outbound) {
        this.chat = chat;
        this.socket = socket;
        this.broker = broker;
        this.outbound = outbound;
    }

    @MessageMapping("/pickup-chat/rooms/{roomId}/messages")
    public void send(@DestinationVariable long roomId, SendMessage request, SimpMessageHeaderAccessor headers) {
        var saved = chat.send(socket.currentUser(headers.getSessionId()), roomId, request.content());
        // 서비스의 트랜잭션이 커밋된 뒤 브로커에 전달한다.
        broker.convertAndSend(PickupChatWebSocket.TOPIC + roomId, saved);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void notifyRequestMemoChanged(RequestMemoChanged event) {
        broker.convertAndSend(PickupChatWebSocket.TOPIC + event.roomId() + PickupChatWebSocket.REQUEST_MEMO_SUFFIX,
                event);
    }

    @MessageExceptionHandler(BusinessException.class)
    public void businessError(BusinessException failure, SimpMessageHeaderAccessor incoming) {
        sendError(failure.getErrorCode(), incoming);
    }

    @MessageExceptionHandler(org.springframework.messaging.MessagingException.class)
    public void invalidMessage(SimpMessageHeaderAccessor incoming) {
        sendError(ErrorCode.INVALID_INPUT, incoming);
    }

    private void sendError(ErrorCode code, SimpMessageHeaderAccessor incoming) {
        var headers = StompHeaderAccessor.create(StompCommand.ERROR);
        headers.setSessionId(incoming.getSessionId());
        headers.setMessage(code.getMessage());
        headers.setNativeHeader("error-code", code.getCode());
        outbound.send(MessageBuilder.createMessage(new byte[0], headers.getMessageHeaders()));
    }

    public record SendMessage(String content) { }
}
