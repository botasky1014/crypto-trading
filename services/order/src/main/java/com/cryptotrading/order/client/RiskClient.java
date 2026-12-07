package com.cryptotrading.order.client;

import com.cryptotrading.api.risk.CheckRequest;
import com.cryptotrading.api.risk.CheckResponse;
import com.cryptotrading.api.risk.RiskServiceGrpc;
import com.cryptotrading.api.risk.Side;
import com.cryptotrading.order.config.OrderProperties;
import com.cryptotrading.order.model.dto.RiskVerdict;
import com.cryptotrading.order.model.entity.Order;
import com.cryptotrading.order.model.enums.OrderSide;
import com.cryptotrading.order.model.enums.OrderType;
import io.grpc.StatusRuntimeException;
import java.math.BigDecimal;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.grpc.client.GrpcChannelFactory;
import org.springframework.stereotype.Component;

/** risk's {@code RiskService.Check} over gRPC (channel {@code risk}, design.md 5.5), with a deadline per call. */
@Component
public class RiskClient {

    private static final Logger log = LoggerFactory.getLogger(RiskClient.class);

    private final RiskServiceGrpc.RiskServiceBlockingStub stub;
    private final OrderProperties properties;

    public RiskClient(GrpcChannelFactory channels, OrderProperties properties) {
        this.stub = RiskServiceGrpc.newBlockingStub(channels.createChannel("risk"));
        this.properties = properties;
    }

    /** Never throws: a failed call is {@link RiskVerdict.Outcome#UNAVAILABLE}. */
    public RiskVerdict check(Order order) {
        CheckRequest request = CheckRequest.newBuilder()
                .setUserId(Objects.requireNonNull(order.getUserId()))
                .setSymbol(Objects.requireNonNull(order.getSymbol()))
                .setSide(order.getSide() == OrderSide.BUY ? Side.BUY : Side.SELL)
                .setType(
                        order.getType() == OrderType.LIMIT
                                ? com.cryptotrading.api.risk.OrderType.LIMIT
                                : com.cryptotrading.api.risk.OrderType.MARKET)
                .setTif(com.cryptotrading.api.risk.TimeInForce.valueOf(
                        Objects.requireNonNull(order.getTif()).name()))
                .setSource(com.cryptotrading.api.risk.OrderSource.valueOf(
                        Objects.requireNonNull(order.getSource()).name()))
                .setQty(plain(order.getQty()))
                .setNotional(plain(order.getNotional()))
                .setLimitPrice(plain(order.getLimitPrice()))
                .build();
        try {
            CheckResponse response = stub.withDeadlineAfter(
                            properties.getRisk().getDeadline().toMillis(), TimeUnit.MILLISECONDS)
                    .check(request);
            return response.getPassed()
                    ? new RiskVerdict(RiskVerdict.Outcome.PASSED, null, "")
                    : new RiskVerdict(RiskVerdict.Outcome.REJECTED, response.getRule(), response.getMessage());
        } catch (StatusRuntimeException e) {
            log.warn("Risk check of order {} failed: {}", order.getId(), e.getStatus());
            return new RiskVerdict(RiskVerdict.Outcome.UNAVAILABLE, null, String.valueOf(e.getStatus()));
        }
    }

    private static String plain(@Nullable BigDecimal value) {
        return value == null ? "" : value.stripTrailingZeros().toPlainString();
    }
}
