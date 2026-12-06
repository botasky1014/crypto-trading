package com.cryptotrading.alpacamock.service.impl;

import com.cryptotrading.alpacamock.model.dto.TradeUpdateDto;
import com.cryptotrading.alpacamock.service.TradeUpdateStreamService;
import java.util.ArrayList;
import java.util.List;
import org.springframework.web.socket.WebSocketSession;

/** Collects the published trade updates instead of sending them. */
class RecordingTradeUpdates implements TradeUpdateStreamService {

    final List<TradeUpdateDto> events = new ArrayList<>();

    @Override
    public void onOpen(WebSocketSession session) {}

    @Override
    public void onMessage(WebSocketSession session, String payload) {}

    @Override
    public void onClose(WebSocketSession session) {}

    @Override
    public void publish(TradeUpdateDto update) {
        events.add(update);
    }

    @Override
    public void clearPending() {}

    @Override
    public int disconnectAll() {
        return 0;
    }

    List<String> eventNames() {
        return events.stream().map(e -> e.event().value()).toList();
    }
}
