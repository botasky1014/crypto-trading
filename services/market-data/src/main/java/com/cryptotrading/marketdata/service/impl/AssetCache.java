package com.cryptotrading.marketdata.service.impl;

import com.cryptotrading.marketdata.config.MarketDataProperties;
import com.cryptotrading.marketdata.config.RedisKeys;
import com.cryptotrading.marketdata.converter.AssetConverter;
import com.cryptotrading.marketdata.mapper.AssetMetaMapper;
import com.cryptotrading.marketdata.model.dto.AssetResponse;
import com.cryptotrading.marketdata.model.entity.AssetMeta;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Two-level cache of the asset rules (P3-T03): Caffeine in each instance, then Redis {@code
 * md:asset:{symbol}} shared by all instances, then table {@code asset_meta}.
 *
 * <p>A change is invalidated by deleting the Redis keys and publishing the symbols on {@code
 * md:assets:invalidate}; every instance (this one included) drops them from Caffeine. Both levels also
 * expire, which bounds how long a missed broadcast or a reader racing with the invalidation can serve old
 * rules. When Redis is unavailable, reads fall back to the database.
 */
@Component
class AssetCache {

    private static final Logger log = LoggerFactory.getLogger(AssetCache.class);

    private final Cache<String, Optional<AssetResponse>> local;
    private final StringRedisTemplate redis;
    private final AssetMetaMapper mapper;
    private final AssetConverter converter;
    private final JsonMapper json;
    private final MarketDataProperties properties;

    AssetCache(
            StringRedisTemplate redis,
            AssetMetaMapper mapper,
            AssetConverter converter,
            JsonMapper json,
            MarketDataProperties properties) {
        this.redis = redis;
        this.mapper = mapper;
        this.converter = converter;
        this.json = json;
        this.properties = properties;
        this.local = Caffeine.newBuilder()
                .expireAfterWrite(properties.getAssets().getLocalCacheTtl())
                .maximumSize(1_000)
                .build();
    }

    Optional<AssetResponse> get(String symbol) {
        return local.get(symbol, this::loadShared);
    }

    /** Removes the symbols from Redis and tells every instance to drop them from its local cache. */
    void invalidate(Collection<String> symbols) {
        if (symbols.isEmpty()) {
            return;
        }
        evictLocal(symbols);
        try {
            redis.delete(symbols.stream().map(RedisKeys::asset).toList());
            redis.convertAndSend(RedisKeys.ASSET_INVALIDATE_CHANNEL, String.join(",", symbols));
        } catch (DataAccessException e) {
            // Other instances keep the old rules until their local entries expire.
            log.warn("Could not invalidate assets {} in Redis: {}", symbols, e.getMessage());
        }
    }

    void evictLocal(Collection<String> symbols) {
        local.invalidateAll(symbols);
    }

    private Optional<AssetResponse> loadShared(String symbol) {
        String key = RedisKeys.asset(symbol);
        try {
            String cached = redis.opsForValue().get(key);
            if (cached != null) {
                return Optional.of(json.readValue(cached, AssetResponse.class));
            }
        } catch (DataAccessException | JacksonException e) {
            log.warn("Asset cache read of {} failed, using the database: {}", symbol, e.getMessage());
        }
        Optional<AssetResponse> fromDatabase = loadFromDatabase(symbol);
        fromDatabase.ifPresent(asset -> store(key, asset));
        return fromDatabase;
    }

    private Optional<AssetResponse> loadFromDatabase(String symbol) {
        AssetMeta row = mapper.selectById(symbol);
        return row == null ? Optional.empty() : Optional.of(converter.toResponse(row));
    }

    private void store(String key, AssetResponse asset) {
        try {
            redis.opsForValue()
                    .set(
                            key,
                            json.writeValueAsString(asset),
                            properties.getAssets().getRedisCacheTtl());
        } catch (DataAccessException e) {
            log.warn("Asset cache write of {} failed: {}", asset.symbol(), e.getMessage());
        }
    }

    /**
     * Writes the rules of every pair into {@code md:assets} and removes pairs that are no longer there. Readers
     * outside market-data use this hash; it has no TTL, so it is rewritten after each sync and periodically.
     */
    void publishAll(List<AssetResponse> assets) {
        try {
            Map<String, String> values = new LinkedHashMap<>();
            for (AssetResponse asset : assets) {
                values.put(asset.symbol(), json.writeValueAsString(asset));
            }
            if (!values.isEmpty()) {
                redis.opsForHash().putAll(RedisKeys.ASSETS, values);
            }
            Object[] gone = redis.<String, String>opsForHash().keys(RedisKeys.ASSETS).stream()
                    .filter(symbol -> !values.containsKey(symbol))
                    .toArray();
            if (gone.length > 0) {
                redis.opsForHash().delete(RedisKeys.ASSETS, gone);
            }
        } catch (DataAccessException e) {
            log.warn("Publishing the asset rules to {} failed: {}", RedisKeys.ASSETS, e.getMessage());
        }
    }

    /** For tests: what this instance holds locally. */
    List<String> localSymbols() {
        return List.copyOf(local.asMap().keySet());
    }
}
