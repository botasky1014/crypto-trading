package com.cryptotrading.alpacamock.service.impl;

import com.cryptotrading.alpacamock.config.MockProperties;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;

/** One WebSocket connection of either stream; sends are thread-safe and bounded. */
class StreamConnection {

    private static final Logger log = LoggerFactory.getLogger(StreamConnection.class);

    private final WebSocketSession session;
    volatile boolean authenticated;
    volatile @Nullable String keyId;

    StreamConnection(WebSocketSession session, MockProperties.Streams settings) {
        this.session = new ConcurrentWebSocketSessionDecorator(
                session, (int) settings.getSendTimeLimit().toMillis(), settings.getSendBufferSizeBytes());
    }

    String id() {
        return session.getId();
    }

    void sendText(String json) {
        send(new TextMessage(json));
    }

    void sendBinary(String json) {
        send(new BinaryMessage(json.getBytes(StandardCharsets.UTF_8)));
    }

    void close(CloseStatus status) {
        try {
            session.close(status);
        } catch (IOException e) {
            log.debug("Closing WebSocket {} failed: {}", id(), e.toString());
        }
    }

    private void send(org.springframework.web.socket.WebSocketMessage<?> message) {
        if (!session.isOpen()) {
            return;
        }
        try {
            session.sendMessage(message);
        } catch (IOException | RuntimeException e) {
            log.info("Sending to WebSocket {} failed, closing it: {}", id(), e.toString());
            close(CloseStatus.SESSION_NOT_RELIABLE);
        }
    }
}
