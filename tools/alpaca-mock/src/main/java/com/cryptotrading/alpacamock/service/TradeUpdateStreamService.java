package com.cryptotrading.alpacamock.service;

import com.cryptotrading.alpacamock.model.dto.TradeUpdateDto;
import org.springframework.web.socket.WebSocketSession;

/** Trade updates WebSocket ({@code /stream}): authentication, {@code listen} and event delivery with faults. */
public interface TradeUpdateStreamService {

    void onOpen(WebSocketSession session);

    void onMessage(WebSocketSession session, String payload);

    void onClose(WebSocketSession session);

    /** Queues an event for every listening connection, in call order (subject to the drop / duplicate / reorder faults). */
    void publish(TradeUpdateDto update);

    /** Forgets an event held back by the reorder fault. */
    void clearPending();

    int disconnectAll();
}
