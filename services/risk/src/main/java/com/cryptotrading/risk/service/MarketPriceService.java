package com.cryptotrading.risk.service;

import com.cryptotrading.risk.model.enums.OrderSide;
import java.math.BigDecimal;
import java.util.Optional;

/** Reference prices from the market data in Redis. */
public interface MarketPriceService {

    /**
     * The price an order is compared with (R04) and a market order's amount is estimated with (R02, R03): the last
     * trade price ({@code md:last:{symbol}}); without one, the best ask for a buy or the best bid for a sell
     * ({@code md:book:{symbol}:*}); empty when there is neither.
     */
    Optional<BigDecimal> referencePrice(String symbol, OrderSide side);
}
