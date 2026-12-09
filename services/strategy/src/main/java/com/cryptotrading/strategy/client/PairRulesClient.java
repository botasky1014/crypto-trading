package com.cryptotrading.strategy.client;

import com.cryptotrading.strategy.model.dto.PairRules;
import java.math.BigDecimal;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * What market-data keeps in Redis for a pair: its rules in the Hash {@code md:assets} (symbol to its asset JSON,
 * rewritten after every sync) and its last trade price in {@code md:last:{symbol}} (P7-T08). Redis errors are not
 * caught here.
 */
@Component
public class PairRulesClient {

    static final String ASSETS = "md:assets";
    static final String LAST_PREFIX = "md:last:";

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final StringRedisTemplate redis;

    public PairRulesClient(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /** The rules of an ACTIVE pair; empty when the pair is unknown, not active or incomplete. */
    public Optional<PairRules> find(String symbol) {
        Object json = redis.opsForHash().get(ASSETS, symbol);
        return json == null ? Optional.empty() : parse(symbol, json.toString());
    }

    /** The last trade price of the pair (field {@code price} of {@code md:last:{symbol}}); empty when unknown. */
    public Optional<BigDecimal> lastPrice(String symbol) {
        Object price = redis.opsForHash().get(LAST_PREFIX + symbol, "price");
        return price == null ? Optional.empty() : Optional.of(new BigDecimal(price.toString()));
    }

    static Optional<PairRules> parse(String symbol, String json) {
        JsonNode node = JSON.readTree(json);
        BigDecimal minOrderSize = decimal(node.get("minOrderSize"));
        BigDecimal qtyIncrement = decimal(node.get("qtyIncrement"));
        BigDecimal priceIncrement = decimal(node.get("priceIncrement"));
        if (!"ACTIVE".equals(node.path("status").asString(""))
                || minOrderSize == null
                || qtyIncrement == null
                || priceIncrement == null
                || qtyIncrement.signum() <= 0
                || priceIncrement.signum() <= 0) {
            return Optional.empty();
        }
        return Optional.of(new PairRules(
                symbol, minOrderSize, qtyIncrement, priceIncrement, decimal(node.get("minOrderNotional"))));
    }

    private static @Nullable BigDecimal decimal(@Nullable JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        // Numbers or strings (market-data writes BigDecimal as a string).
        return new BigDecimal(node.asString());
    }
}
