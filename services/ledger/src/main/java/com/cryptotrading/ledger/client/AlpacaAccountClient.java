package com.cryptotrading.ledger.client;

import com.cryptotrading.alpaca.client.AlpacaTradingApi;
import com.cryptotrading.alpaca.model.Symbol;
import com.cryptotrading.alpaca.model.trading.Account;
import com.cryptotrading.alpaca.model.trading.Activity;
import com.cryptotrading.alpaca.model.trading.Position;
import com.cryptotrading.ledger.model.Accounts;
import com.cryptotrading.ledger.model.FeeAdjustments.DayAsset;
import com.cryptotrading.ledger.model.dto.AlpacaHoldings;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * The Alpaca account's cash and crypto positions, through the starter's client, each call after a BACKGROUND rate
 * limit token.
 */
@Component
public class AlpacaAccountClient {

    private static final Logger log = LoggerFactory.getLogger(AlpacaAccountClient.class);

    private static final String QUOTE_SUFFIX = Accounts.USD;

    /** Alpaca's page size of {@code listActivities}; a shorter page is the last one. */
    static final int ACTIVITY_PAGE_SIZE = 100;

    /** Pages read at most in one call, against a client that keeps returning the same page. */
    static final int MAX_ACTIVITY_PAGES = 1000;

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

    /**
     * The crypto fees ({@code CFEE}) of the UTC days {@code first} to {@code last}, per day (the activity's
     * {@code date}) and charged asset, as positive amounts. A buy's fee is in the base asset ({@code qty} &lt; 0), a
     * sell's in the quote currency ({@code net_amount} &lt; 0). The query asks a day more on both sides, because
     * Alpaca posts the activities after the day; activities outside the days are dropped.
     *
     * @throws IllegalStateException when no rate limit token was granted
     * @throws com.cryptotrading.alpaca.error.AlpacaException when Alpaca fails (retried by the starter)
     */
    public Map<DayAsset, BigDecimal> cryptoFees(LocalDate first, LocalDate last) {
        var after = first.minusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC);
        var until = last.plusDays(2).atStartOfDay().toInstant(ZoneOffset.UTC);
        Map<DayAsset, BigDecimal> fees = new TreeMap<>();
        @Nullable String pageToken = null;
        for (int page = 0; page < MAX_ACTIVITY_PAGES; page++) {
            tokens.acquire();
            List<Activity> activities = tradingApi.listActivities(Activity.CRYPTO_FEE, after, until, pageToken);
            for (Activity activity : activities) {
                addFee(fees, activity, first, last);
            }
            if (activities.size() < ACTIVITY_PAGE_SIZE) {
                return fees;
            }
            pageToken = activities.getLast().id();
        }
        throw new IllegalStateException("More than " + MAX_ACTIVITY_PAGES + " pages of CFEE activities");
    }

    private static void addFee(Map<DayAsset, BigDecimal> fees, Activity activity, LocalDate first, LocalDate last) {
        LocalDate day = activity.date();
        String symbol = activity.symbol();
        if (day == null || symbol == null) {
            log.warn("CFEE activity {} without date or symbol, ignored", activity.id());
            return;
        }
        if (day.isBefore(first) || day.isAfter(last)) {
            return;
        }
        BigDecimal qty = activity.qty();
        if (qty != null && qty.signum() != 0) {
            fees.merge(new DayAsset(day, asset(symbol)), qty.negate(), BigDecimal::add);
        }
        BigDecimal netAmount = activity.netAmount();
        if (netAmount != null && netAmount.signum() != 0) {
            fees.merge(new DayAsset(day, quote(symbol)), netAmount.negate(), BigDecimal::add);
        }
    }

    /** The quote currency of an activity's pair ({@code BTC/USD} or {@code BTCUSD}). */
    static String quote(String symbol) {
        if (symbol.contains("/")) {
            return Symbol.parse(symbol).quote();
        }
        if (symbol.length() > QUOTE_SUFFIX.length() && symbol.endsWith(QUOTE_SUFFIX)) {
            return QUOTE_SUFFIX;
        }
        throw new IllegalArgumentException("Unexpected Alpaca symbol: " + symbol);
    }
}
