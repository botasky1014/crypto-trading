package com.cryptotrading.alpacamock.controller;

import com.cryptotrading.alpacamock.service.TradeUpdateStreamService;
import java.nio.charset.StandardCharsets;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.AbstractWebSocketHandler;

/** WebSocket endpoint {@code /stream}; requests may come as text or binary frames. */
@Component
public class TradeUpdatesSocketHandler extends AbstractWebSocketHandler {

    private final TradeUpdateStreamService service;

    public TradeUpdatesSocketHandler(TradeUpdateStreamService service) {
        this.service = service;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        service.onOpen(session);
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        service.onMessage(session, message.getPayload());
    }

    @Override
    protected void handleBinaryMessage(WebSocketSession session, BinaryMessage message) {
        service.onMessage(
                session, StandardCharsets.UTF_8.decode(message.getPayload()).toString());
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        service.onClose(session);
    }
}
