package com.cryptotrading.alpacamock.config;

import com.cryptotrading.alpacamock.controller.MarketDataSocketHandler;
import com.cryptotrading.alpacamock.controller.TradeUpdatesSocketHandler;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.server.standard.ServletServerContainerFactoryBean;

/** The two Alpaca stream endpoints, at the same paths as on Alpaca. */
@Configuration
@EnableWebSocket
public class WebSocketConfig implements WebSocketConfigurer {

    /** Crypto market data stream (Alpaca: wss://stream.data.alpaca.markets/v1beta3/crypto/us). */
    public static final String MARKET_DATA_PATH = "/v1beta3/crypto/us";

    /** Trade updates stream (Alpaca: wss://paper-api.alpaca.markets/stream). */
    public static final String TRADE_UPDATES_PATH = "/stream";

    private final MarketDataSocketHandler marketData;
    private final TradeUpdatesSocketHandler tradeUpdates;

    public WebSocketConfig(MarketDataSocketHandler marketData, TradeUpdatesSocketHandler tradeUpdates) {
        this.marketData = marketData;
        this.tradeUpdates = tradeUpdates;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(marketData, MARKET_DATA_PATH).setAllowedOrigins("*");
        registry.addHandler(tradeUpdates, TRADE_UPDATES_PATH).setAllowedOrigins("*");
    }

    @Bean
    public ServletServerContainerFactoryBean webSocketContainer() {
        ServletServerContainerFactoryBean container = new ServletServerContainerFactoryBean();
        container.setMaxTextMessageBufferSize(64 * 1024);
        container.setMaxBinaryMessageBufferSize(64 * 1024);
        return container;
    }
}
