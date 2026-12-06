package com.cryptotrading.alpacaprobe.controller;

import com.cryptotrading.alpaca.model.marketdata.Orderbook;
import com.cryptotrading.alpaca.model.marketdata.PriceLevel;
import com.cryptotrading.alpaca.model.stream.MinuteBar;
import com.cryptotrading.alpaca.model.stream.OrderbookUpdate;
import com.cryptotrading.alpaca.model.stream.QuoteTick;
import com.cryptotrading.alpaca.model.stream.TradeTick;
import com.cryptotrading.alpaca.model.stream.TradeUpdate;
import com.cryptotrading.alpaca.model.trading.Account;
import com.cryptotrading.alpaca.model.trading.Activity;
import com.cryptotrading.alpaca.model.trading.Asset;
import com.cryptotrading.alpaca.model.trading.Order;
import com.cryptotrading.alpaca.model.trading.Position;
import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/** Plain-text output of the commands; decimals are printed exactly as received. */
final class Formats {

    private Formats() {}

    static String num(@Nullable BigDecimal value) {
        return value == null ? "-" : value.toPlainString();
    }

    static String text(@Nullable Object value) {
        return value == null ? "-" : value.toString();
    }

    static String account(Account a) {
        return String.join(
                "\n",
                "id                  " + a.id(),
                "account_number      " + text(a.accountNumber()),
                "status              " + a.status() + " (crypto " + text(a.cryptoStatus()) + ")",
                "currency            " + text(a.currency()),
                "cash                " + num(a.cash()),
                "equity              " + num(a.equity()),
                "last_equity         " + num(a.lastEquity()),
                "portfolio_value     " + num(a.portfolioValue()),
                "buying_power        " + num(a.buyingPower()),
                "non_marginable_bp   " + num(a.nonMarginableBuyingPower()),
                "trading_blocked     " + a.tradingBlocked() + ", account_blocked " + a.accountBlocked(),
                "created_at          " + text(a.createdAt()));
    }

    static String assets(List<Asset> assets) {
        StringBuilder out = new StringBuilder(String.format(
                Locale.ROOT,
                "%-10s %-8s %-9s %-12s %-16s %-14s %s%n",
                "symbol",
                "status",
                "tradable",
                "min_order",
                "min_increment",
                "price_incr",
                "id"));
        for (Asset a : assets) {
            out.append(String.format(
                    Locale.ROOT,
                    "%-10s %-8s %-9s %-12s %-16s %-14s %s%n",
                    a.symbol(),
                    a.status(),
                    a.tradable(),
                    num(a.minOrderSize()),
                    num(a.minTradeIncrement()),
                    num(a.priceIncrement()),
                    a.id()));
        }
        return out.toString().stripTrailing();
    }

    static String orderbook(String symbol, Orderbook book, int depth) {
        StringBuilder out = new StringBuilder(symbol + " at " + book.time() + "\n");
        out.append(String.format(Locale.ROOT, "%-24s | %s%n", "bids (price x size)", "asks (price x size)"));
        for (int i = 0; i < depth; i++) {
            String bid = i < book.bids().size() ? level(book.bids().get(i)) : "";
            String ask = i < book.asks().size() ? level(book.asks().get(i)) : "";
            if (bid.isEmpty() && ask.isEmpty()) {
                break;
            }
            out.append(String.format(Locale.ROOT, "%-24s | %s%n", bid, ask));
        }
        out.append("levels: ")
                .append(book.bids().size())
                .append(" bids, ")
                .append(book.asks().size())
                .append(" asks");
        return out.toString();
    }

    private static String level(PriceLevel level) {
        return num(level.price()) + " x " + num(level.size());
    }

    static String order(Order o) {
        return String.join(
                "\n",
                "id                " + o.id(),
                "client_order_id   " + o.clientOrderId(),
                "symbol / side     " + o.symbol() + " " + lower(o.side()),
                "type / tif        " + lower(o.type()) + " " + lower(o.timeInForce()),
                "qty / notional    " + num(o.qty()) + " / " + num(o.notional()),
                "limit_price       " + num(o.limitPrice()),
                "status            " + lower(o.status()),
                "filled            " + num(o.filledQty()) + " @ avg " + num(o.filledAvgPrice()),
                "created / updated " + text(o.createdAt()) + " / " + text(o.updatedAt()),
                "filled / canceled " + text(o.filledAt()) + " / " + text(o.canceledAt()));
    }

    static String orderLine(Order o) {
        return String.format(
                Locale.ROOT,
                "%s  %-8s %-4s %-6s qty %-12s limit %-10s %-16s filled %s  (%s)",
                o.id(),
                o.symbol(),
                lower(o.side()),
                lower(o.type()),
                num(o.qty() != null ? o.qty() : o.notional()),
                num(o.limitPrice()),
                lower(o.status()),
                num(o.filledQty()),
                o.clientOrderId());
    }

    static String position(Position p) {
        return String.format(
                Locale.ROOT,
                "%-9s qty %-14s available %-14s avg %-14s price %-12s value %-14s P/L %s",
                p.symbol(),
                num(p.qty()),
                num(p.qtyAvailable()),
                num(p.avgEntryPrice()),
                num(p.currentPrice()),
                num(p.marketValue()),
                num(p.unrealizedPl()));
    }

    static String activity(Activity a) {
        return String.format(
                Locale.ROOT,
                "%-6s %-10s %-24s %-9s %-4s qty %-14s price %-12s net %-10s %s",
                a.activityType(),
                text(a.date()),
                text(a.transactionTime()),
                text(a.symbol()),
                text(a.side()),
                num(a.qty()),
                num(a.price()),
                num(a.netAmount()),
                text(a.description()));
    }

    static String trade(TradeTick t) {
        return "trade  " + t.symbol() + " " + num(t.price()) + " x " + num(t.size()) + " taker " + text(t.takerSide())
                + " " + t.time();
    }

    static String quote(QuoteTick q) {
        return "quote  " + q.symbol() + " bid " + num(q.bidPrice()) + " x " + num(q.bidSize()) + " / ask "
                + num(q.askPrice()) + " x " + num(q.askSize()) + " " + q.time();
    }

    static String book(OrderbookUpdate b) {
        return "book   " + b.symbol() + (b.reset() ? " snapshot" : " update  ") + " "
                + b.bids().size() + " bids " + b.asks().size() + " asks" + bestOf(b) + " " + b.time();
    }

    private static String bestOf(OrderbookUpdate b) {
        String bid = b.bids().isEmpty() ? "" : " best bid " + level(b.bids().getFirst());
        String ask = b.asks().isEmpty() ? "" : " best ask " + level(b.asks().getFirst());
        return bid + ask;
    }

    static String bar(MinuteBar b) {
        return "bar    " + b.symbol() + " " + b.time() + " o " + num(b.open()) + " h " + num(b.high()) + " l "
                + num(b.low()) + " c " + num(b.close()) + " v " + num(b.volume());
    }

    static String tradeUpdate(TradeUpdate u) {
        Order o = u.order();
        String order = o == null
                ? "order unreadable"
                : o.clientOrderId() + " " + o.symbol() + " " + lower(o.side()) + " status " + lower(o.status())
                        + " filled " + num(o.filledQty());
        String fill = u.price() == null
                ? ""
                : " | " + num(u.qty()) + " @ " + num(u.price()) + ", position " + num(u.positionQty());
        return "update " + u.eventName() + " " + order + fill + " " + text(u.timestamp());
    }

    static String lower(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT);
    }
}
