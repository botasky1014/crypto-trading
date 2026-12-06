package com.cryptotrading.marketdata.listener;

import com.cryptotrading.marketdata.service.AssetService;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.stereotype.Component;

/**
 * Redis channel {@code md:assets:invalidate} (subscribed in RedisPubSubConfig): drops the symbols that
 * another instance (or this one) changed from the local asset cache.
 */
@Component
public class AssetInvalidationListener implements MessageListener {

    private final AssetService assetService;

    public AssetInvalidationListener(AssetService assetService) {
        this.assetService = assetService;
    }

    @Override
    public void onMessage(Message message, byte @Nullable [] pattern) {
        List<String> symbols = Arrays.stream(new String(message.getBody(), StandardCharsets.UTF_8).split(","))
                .map(String::strip)
                .filter(symbol -> !symbol.isEmpty())
                .toList();
        assetService.evictLocal(symbols);
    }
}
