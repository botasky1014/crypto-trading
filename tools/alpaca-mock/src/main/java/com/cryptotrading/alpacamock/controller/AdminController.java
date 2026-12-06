package com.cryptotrading.alpacamock.controller;

import com.cryptotrading.alpacamock.model.dto.DisconnectRequest;
import com.cryptotrading.alpacamock.model.dto.DisconnectResult;
import com.cryptotrading.alpacamock.model.dto.FaultRequest;
import com.cryptotrading.alpacamock.model.dto.FaultSettings;
import com.cryptotrading.alpacamock.model.dto.ReplayStatus;
import com.cryptotrading.alpacamock.model.dto.SetOrderbookRequest;
import com.cryptotrading.alpacamock.model.enums.StreamName;
import com.cryptotrading.alpacamock.service.ExchangeService;
import com.cryptotrading.alpacamock.service.FaultService;
import com.cryptotrading.alpacamock.service.MarketDataStreamService;
import com.cryptotrading.alpacamock.service.ReplayService;
import com.cryptotrading.alpacamock.service.TradeUpdateStreamService;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.node.ObjectNode;

/** Management API of the mock (not part of Alpaca): reset, fault injection, order books, replay status. */
@RestController
@RequestMapping("/admin")
public class AdminController {

    private final ExchangeService exchange;
    private final FaultService faults;
    private final MarketDataStreamService marketData;
    private final TradeUpdateStreamService tradeUpdates;
    private final ReplayService replay;

    public AdminController(
            ExchangeService exchange,
            FaultService faults,
            MarketDataStreamService marketData,
            TradeUpdateStreamService tradeUpdates,
            ReplayService replay) {
        this.exchange = exchange;
        this.faults = faults;
        this.marketData = marketData;
        this.tradeUpdates = tradeUpdates;
        this.replay = replay;
    }

    /**
     * Back to the initial state: account, orders, activities, market data and faults. Open WebSocket
     * connections stay; the replay starts again from the beginning.
     */
    @PostMapping("/reset")
    public ResponseEntity<Void> reset() {
        faults.clear();
        tradeUpdates.clearPending();
        exchange.reset();
        replay.restart();
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/faults")
    public FaultSettings faults() {
        return faults.settings();
    }

    /** Replaces all faults; fields left out are off. */
    @PostMapping("/faults")
    public FaultSettings setFaults(@RequestBody FaultRequest request) {
        return faults.update(request.toSettings());
    }

    @DeleteMapping("/faults")
    public ResponseEntity<Void> clearFaults() {
        faults.clear();
        return ResponseEntity.noContent().build();
    }

    /** Closes WebSocket connections now (clients see a close frame, code 1001). */
    @PostMapping("/faults/disconnect")
    public DisconnectResult disconnect(@RequestBody(required = false) @Nullable DisconnectRequest request) {
        StreamName stream = request == null || request.stream() == null ? StreamName.ALL : request.stream();
        int closed = 0;
        if (stream != StreamName.TRADE_UPDATES) {
            closed += marketData.disconnectAll();
        }
        if (stream != StreamName.MARKET_DATA) {
            closed += tradeUpdates.disconnectAll();
        }
        return new DisconnectResult(closed);
    }

    /** Sets the order book of one pair; subscribers get it as a snapshot and open orders are matched. */
    @PostMapping("/orderbooks")
    public ResponseEntity<Void> setOrderbook(@RequestBody SetOrderbookRequest request) {
        java.util.List<ObjectNode> messages = exchange.setOrderbook(request);
        marketData.broadcast(messages);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/replay")
    public ReplayStatus replay() {
        return replay.status();
    }
}
