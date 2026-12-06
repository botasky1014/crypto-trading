package com.cryptotrading.alpacamock.controller;

import com.cryptotrading.alpacamock.service.MarketDataStreamService;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

/** WebSocket endpoint {@code /v1beta3/crypto/us}; the protocol lives in {@link MarketDataStreamService}. */
@Component
public class MarketDataSocketHandler extends TextWebSocketHandler {

    private final MarketDataStreamService service;

    public MarketDataSocketHandler(MarketDataStreamService service) {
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
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        service.onClose(session);
    }
}
