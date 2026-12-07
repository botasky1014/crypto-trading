package com.cryptotrading.risk.service.impl;

import com.cryptotrading.risk.config.RedisKeys;
import com.cryptotrading.risk.config.RiskProperties;
import com.cryptotrading.risk.model.dto.AssetRules;
import com.cryptotrading.risk.service.AssetRulesService;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.util.Collection;
import java.util.Optional;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/**
 * Caffeine in front of Redis {@code md:assets}. Unknown pairs are cached too (as empty), so a flood of orders
 * for a wrong symbol does not reach Redis each time. Entries expire after {@code risk.assets.local-cache-ttl}
 * and are dropped at once when market-data publishes an invalidation. A Redis failure propagates: the check
 * fails instead of passing an order whose rules are unknown.
 */
@Service
class AssetRulesServiceImpl implements AssetRulesService {

    private final StringRedisTemplate redis;
    private final JsonMapper json;
    private final Cache<String, Optional<AssetRules>> local;

    AssetRulesServiceImpl(StringRedisTemplate redis, JsonMapper json, RiskProperties properties) {
        this.redis = redis;
        this.json = json;
        this.local = Caffeine.newBuilder()
                .expireAfterWrite(properties.getAssets().getLocalCacheTtl())
                .maximumSize(1_000)
                .build();
    }

    @Override
    public Optional<AssetRules> find(String symbol) {
        return local.get(symbol, this::load);
    }

    @Override
    public void evict(Collection<String> symbols) {
        local.invalidateAll(symbols);
    }

    private Optional<AssetRules> load(String symbol) {
        String value = redis.<String, String>opsForHash().get(RedisKeys.ASSETS, symbol);
        return value == null ? Optional.empty() : Optional.of(json.readValue(value, AssetRules.class));
    }
}
