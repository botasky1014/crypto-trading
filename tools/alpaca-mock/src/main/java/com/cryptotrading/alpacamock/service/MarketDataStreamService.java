package com.cryptotrading.alpacamock.service;

import java.util.List;
import org.springframework.web.socket.WebSocketSession;
import tools.jackson.databind.node.ObjectNode;

/** Market data WebSocket ({@code /v1beta3/crypto/us}): Alpaca's protocol, subscriptions and fan-out. */
public interface MarketDataStreamService {

    void onOpen(WebSocketSession session);

    void onMessage(WebSocketSession session, String payload);

    void onClose(WebSocketSession session);

    /** Sends each data message to the connections subscribed to its channel and symbol. */
    void broadcast(List<ObjectNode> messages);

    /** Closes every connection (fault injection); returns how many were open. */
    int disconnectAll();
}
