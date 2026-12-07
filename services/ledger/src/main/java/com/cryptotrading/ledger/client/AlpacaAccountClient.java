package com.cryptotrading.ledger.client;

import com.cryptotrading.alpaca.client.AlpacaTradingApi;
import com.cryptotrading.alpaca.model.Symbol;
import com.cryptotrading.alpaca.model.trading.Account;
import com.cryptotrading.alpaca.model.trading.Position;
import com.cryptotrading.ledger.model.Accounts;
import com.cryptotrading.ledger.model.dto.AlpacaHoldings;
import java.math.BigDecimal;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.stereotype.Component;

/**
 * The Alpaca account's cash and crypto positions, through the starter's client, each call after a BACKGROUND rate
 * limit token.
 */
@Component
public class AlpacaAccountClient {

    private static final String QUOTE_SUFFIX = Accounts.USD;

    private final AlpacaTradingApi tradingApi;
    private final BackgroundTokens tokens;

    AlpacaAccountClient(AlpacaTradingApi tradingApi, BackgroundTokens tokens) {
        this.tradingApi = tradingApi;
        this.tokens = tokens;
    }

    /**
     * USD from the account's {@code cash} (money reserved by open orders still belongs to the account) and the
     * {@code qty} of every position, by asset.
     *
     * @throws IllegalStateException when no rate limit token was granted or Alpaca reports no cash
     * @throws com.cryptotrading.alpaca.error.AlpacaException when Alpaca fails (retried by the starter)
     */
    public AlpacaHoldings holdings() {
        tokens.acquire();
        Account account = tradingApi.getAccount();
        tokens.acquire();
        var positions = tradingApi.listPositions();

        BigDecimal cash = account.cash();
        if (cash == null) {
            throw new IllegalStateException("Alpaca account " + account.id() + " reports no cash");
        }
        Map<String, BigDecimal> balances = new TreeMap<>();
        balances.put(Accounts.USD, cash);
        for (Position position : positions) {
            balances.merge(asset(position.symbol()), position.qty(), BigDecimal::add);
        }
        return new AlpacaHoldings(account.id(), balances);
    }

    /** The held asset of a position: Alpaca writes crypto symbols without the slash ({@code BTCUSD} is BTC). */
    static String asset(String positionSymbol) {
        if (positionSymbol.contains("/")) {
            return Symbol.parse(positionSymbol).base();
        }
        if (positionSymbol.length() > QUOTE_SUFFIX.length() && positionSymbol.endsWith(QUOTE_SUFFIX)) {
            return positionSymbol.substring(0, positionSymbol.length() - QUOTE_SUFFIX.length());
        }
        throw new IllegalArgumentException("Unexpected Alpaca position symbol: " + positionSymbol);
    }
}
