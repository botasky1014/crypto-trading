package com.cryptotrading.risk.listener;

import com.cryptotrading.risk.service.AssetRulesService;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.stereotype.Component;

/**
 * Redis channel {@code md:assets:invalidate} (published by market-data after a sync changed rules): drops the
 * symbols from the local cache, so the next check reads the new rules from {@code md:assets}.
 */
@Component
public class AssetInvalidationListener implements MessageListener {

    private final AssetRulesService assetRules;

    public AssetInvalidationListener(AssetRulesService assetRules) {
        this.assetRules = assetRules;
    }

    @Override
    public void onMessage(Message message, byte @Nullable [] pattern) {
        List<String> symbols = Arrays.stream(new String(message.getBody(), StandardCharsets.UTF_8).split(","))
                .map(String::strip)
                .filter(symbol -> !symbol.isEmpty())
                .toList();
        assetRules.evict(symbols);
    }
}
