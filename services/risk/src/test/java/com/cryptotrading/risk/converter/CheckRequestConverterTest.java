package com.cryptotrading.risk.converter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cryptotrading.api.risk.CheckRequest;
import com.cryptotrading.api.risk.OrderSource;
import com.cryptotrading.api.risk.OrderType;
import com.cryptotrading.api.risk.Side;
import com.cryptotrading.api.risk.TimeInForce;
import com.cryptotrading.risk.model.dto.CheckResult;
import com.cryptotrading.risk.model.dto.OrderCheck;
import com.cryptotrading.risk.model.enums.RiskRule;
import java.math.BigDecimal;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;

class CheckRequestConverterTest {

    final CheckRequestConverter converter = new CheckRequestConverter();

    static CheckRequest limitBuy(UnaryOperator<CheckRequest.Builder> change) {
        return change.apply(CheckRequest.newBuilder()
                        .setUserId("user-1")
                        .setSymbol("BTC/USD")
                        .setSide(Side.BUY)
                        .setType(OrderType.LIMIT)
                        .setQty("0.001")
                        .setLimitPrice("50000")
                        .setTif(TimeInForce.GTC)
                        .setSource(OrderSource.MANUAL))
                .build();
    }

    @Test
    void parsesAWellFormedRequest() {
        OrderCheck order = converter.toOrderCheck(limitBuy(b -> b));

        assertThat(order.qty()).isEqualByComparingTo("0.001");
        assertThat(order.notional()).isNull();
        assertThat(order.limitPrice()).isEqualByComparingTo(new BigDecimal("50000"));
    }

    @Test
    void rejectsMalformedRequests() {
        assertThatThrownBy(() -> converter.toOrderCheck(limitBuy(b -> b.setUserId(""))))
                .hasMessageContaining("user_id");
        assertThatThrownBy(() -> converter.toOrderCheck(limitBuy(b -> b.setSide(Side.SIDE_UNSPECIFIED))))
                .hasMessageContaining("side");
        assertThatThrownBy(() -> converter.toOrderCheck(limitBuy(b -> b.setQty("abc"))))
                .hasMessageContaining("qty");
        assertThatThrownBy(() -> converter.toOrderCheck(limitBuy(b -> b.setNotional("10"))))
                .hasMessageContaining("exactly one");
        assertThatThrownBy(() -> converter.toOrderCheck(limitBuy(b -> b.clearLimitPrice())))
                .hasMessageContaining("limit_price");
        assertThatThrownBy(() -> converter.toOrderCheck(limitBuy(b -> b.setType(OrderType.MARKET))))
                .hasMessageContaining("limit_price");
        assertThatThrownBy(() -> converter.toOrderCheck(limitBuy(b -> b.setTif(TimeInForce.TIME_IN_FORCE_UNSPECIFIED))))
                .hasMessageContaining("tif");
    }

    @Test
    void writesTheRuleCode() {
        assertThat(converter.toResponse(CheckResult.reject(RiskRule.R04, "far")).getRule())
                .isEqualTo("R04");
        assertThat(converter.toResponse(CheckResult.pass()).getRule()).isEmpty();
    }
}
