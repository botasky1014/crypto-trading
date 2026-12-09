package com.cryptotrading.strategy.strategy;

import static org.assertj.core.api.Assertions.assertThat;

import com.cryptotrading.strategy.model.dto.PairRules;
import com.cryptotrading.strategy.model.dto.ParamViolation;
import com.cryptotrading.strategy.model.enums.StrategyType;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class StrategyParamsTest {

    static final JsonMapper JSON = JsonMapper.builder().build();
    static final PairRules BTC = new PairRules(
            "BTC/USD", new BigDecimal("0.0001"), new BigDecimal("0.000001"), new BigDecimal("0.01"), BigDecimal.TEN);
    static final PairRules NO_MINIMUM =
            new PairRules("ETH/USD", new BigDecimal("0.001"), new BigDecimal("0.001"), new BigDecimal("0.1"), null);
    static final List<String> INTERVALS = List.of("1h", "1d", "1w");

    static List<String> check(StrategyType type, Map<String, Object> params, PairRules pair) {
        JsonNode tree = JSON.valueToTree(params);
        return StrategyParams.check(type, tree, pair, INTERVALS).stream()
                .map(ParamViolation::field)
                .toList();
    }

    static List<String> rules(StrategyType type, Map<String, Object> params) {
        return StrategyParams.check(type, JSON.valueToTree(params), BTC, INTERVALS).stream()
                .map(v -> v.field() + ":" + v.rule())
                .toList();
    }

    @Test
    void movingAverageNeedsAFasterFastLineAndAnAmountWithinTheLimits() {
        Map<String, Object> ok = Map.of("timeframe", "1h", "fastPeriod", 5, "slowPeriod", 6, "amount", "10");
        assertThat(rules(StrategyType.MA_CROSS, ok)).isEmpty();
        assertThat(rules(
                        StrategyType.MA_CROSS,
                        Map.of("timeframe", "1h", "fastPeriod", 6, "slowPeriod", 6, "amount", "200000")))
                .containsExactly("slowPeriod:greaterThanFast");
        assertThat(rules(
                        StrategyType.MA_CROSS,
                        Map.of(
                                "timeframe",
                                "1h",
                                "fastPeriod",
                                5,
                                "slowPeriod",
                                6,
                                "amount",
                                "200000.000000000000000001")))
                .containsExactly("amount:maxNotional");
    }

    @Test
    void gridLevelsFollowThePairsIncrementsAndLimits() {
        Map<String, Object> ok = Map.of("lowerPrice", "100", "upperPrice", "200", "gridCount", 10, "qtyPerGrid", "0.1");
        assertThat(rules(StrategyType.GRID, ok)).isEmpty();
        assertThat(rules(
                        StrategyType.GRID,
                        Map.of("lowerPrice", "0", "upperPrice", "200", "gridCount", 2, "qtyPerGrid", "0.1")))
                .containsExactly("lowerPrice:positive");
        assertThat(rules(
                        StrategyType.GRID,
                        Map.of("lowerPrice", "200", "upperPrice", "100.001", "gridCount", 2, "qtyPerGrid", "0.1")))
                .containsExactly("upperPrice:greaterThanLower");
        // A step of 0.005 is finer than the 0.01 price increment.
        assertThat(rules(
                        StrategyType.GRID,
                        Map.of("lowerPrice", "100", "upperPrice", "100.05", "gridCount", 10, "qtyPerGrid", "0.1")))
                .containsExactly("gridCount:stepTooSmall");
        // 2 BTC at 200,000 is 400,000 USD.
        assertThat(rules(
                        StrategyType.GRID,
                        Map.of("lowerPrice", "100000", "upperPrice", "200000", "gridCount", 2, "qtyPerGrid", "2")))
                .containsExactly("qtyPerGrid:maxNotional");
    }

    @Test
    void dcaUsesTheConfiguredIntervalsAndTenUsdWhenThePairHasNoMinimum() {
        assertThat(StrategyParams.check(
                        StrategyType.DCA,
                        JSON.valueToTree(Map.of("interval", "1w", "amount", "10")),
                        BTC,
                        List.of("1h", "1d")))
                .containsExactly(new ParamViolation("interval", "notAllowed"));
        assertThat(check(StrategyType.DCA, Map.of("interval", "1d", "amount", "9.999"), NO_MINIMUM))
                .containsExactly("amount");
        assertThat(check(StrategyType.DCA, Map.of("interval", "1d", "amount", "10"), NO_MINIMUM))
                .isEmpty();
        assertThat(StrategyParams.minNotional(NO_MINIMUM)).isEqualByComparingTo("10");
    }
}
