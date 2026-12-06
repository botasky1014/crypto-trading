package com.cryptotrading.marketdata.service.impl;

import com.cryptotrading.marketdata.config.RedisKeys;
import com.cryptotrading.marketdata.model.dto.MarketSnapshotResponse;
import com.cryptotrading.marketdata.model.dto.PriceLevelResponse;
import com.cryptotrading.marketdata.service.MarketSnapshotService;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

@Service
public class MarketSnapshotServiceImpl implements MarketSnapshotService {

    private final StringRedisTemplate redis;
    private final Symbols symbols;

    public MarketSnapshotServiceImpl(StringRedisTemplate redis, Symbols symbols) {
        this.redis = redis;
        this.symbols = symbols;
    }

    @Override
    public MarketSnapshotResponse snapshot(String pathSymbol) {
        String symbol = symbols.known(pathSymbol);
        Map<Object, Object> last = redis.opsForHash().entries(RedisKeys.last(symbol));
        List<PriceLevelResponse> bids = levels(redis.opsForZSet().reverseRange(RedisKeys.bookBids(symbol), 0, -1));
        List<PriceLevelResponse> asks = levels(redis.opsForZSet().range(RedisKeys.bookAsks(symbol), 0, -1));
        String time = text(last, RedisKeys.LAST_TIME);
        return new MarketSnapshotResponse(
                symbol,
                decimal(last, RedisKeys.LAST_PRICE),
                time == null ? null : Instant.parse(time),
                decimal(last, RedisKeys.LAST_OPEN_24H),
                decimal(last, RedisKeys.LAST_CHANGE_24H),
                decimal(last, RedisKeys.LAST_CHANGE_PERCENT_24H),
                bids,
                asks);
    }

    /** Members are {@code <price>:<size>} (OrderBookPublisher). */
    private static List<PriceLevelResponse> levels(@Nullable Collection<String> members) {
        if (members == null) {
            return List.of();
        }
        return members.stream()
                .map(member -> {
                    int colon = member.indexOf(':');
                    return new PriceLevelResponse(
                            new BigDecimal(member.substring(0, colon)), new BigDecimal(member.substring(colon + 1)));
                })
                .toList();
    }

    private static @Nullable String text(Map<Object, Object> hash, String field) {
        Object value = hash.get(field);
        return value == null ? null : value.toString();
    }

    private static @Nullable BigDecimal decimal(Map<Object, Object> hash, String field) {
        String value = text(hash, field);
        return value == null ? null : new BigDecimal(value);
    }
}
