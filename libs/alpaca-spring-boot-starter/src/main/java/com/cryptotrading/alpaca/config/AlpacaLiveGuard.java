package com.cryptotrading.alpaca.config;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Live protection (design.md 8.3): the system never talks to a live Alpaca account.
 *
 * <p>Rules, checked for every endpoint at startup:
 *
 * <ul>
 *   <li>a host under {@code alpaca.markets} must be one of the allowed hosts of that endpoint
 *       (trading: {@code paper-api.alpaca.markets}; market data: {@code data.alpaca.markets} /
 *       {@code stream.data.alpaca.markets}) and use TLS ({@code https} / {@code wss});
 *   <li>any other host must be listed in {@code alpaca.mock-hosts} (alpaca-mock);
 *   <li>the URL carries no user info.
 * </ul>
 *
 * The live trading host {@code api.alpaca.markets} therefore always fails, whatever else is
 * configured. Clients call {@link #check(AlpacaProperties)} again when they are built.
 */
public final class AlpacaLiveGuard {

    static final String ALPACA_DOMAIN = "alpaca.markets";
    static final Set<String> TRADING_HOSTS = Set.of("paper-api.alpaca.markets");
    static final Set<String> MARKET_DATA_HOSTS = Set.of("data.alpaca.markets", "stream.data.alpaca.markets");

    private AlpacaLiveGuard(AlpacaProperties properties) {
        check(properties);
    }

    /** Created by the auto-configuration, so a bad configuration fails the startup. */
    static AlpacaLiveGuard verify(AlpacaProperties properties) {
        return new AlpacaLiveGuard(properties);
    }

    /**
     * Fails with {@link AlpacaLiveEndpointException} listing every problem. The message never contains
     * credentials.
     */
    public static void check(AlpacaProperties properties) {
        List<String> problems = new ArrayList<>();
        Set<String> mockHosts = lowerCase(properties.getMockHosts());
        checkEndpoint(problems, "alpaca.trading-url", properties.getTradingUrl(), TRADING_HOSTS, "https", mockHosts);
        checkEndpoint(
                problems,
                "alpaca.trade-updates-stream-url",
                properties.getTradeUpdatesStreamUrl(),
                TRADING_HOSTS,
                "wss",
                mockHosts);
        checkEndpoint(problems, "alpaca.data-url", properties.getDataUrl(), MARKET_DATA_HOSTS, "https", mockHosts);
        checkEndpoint(
                problems,
                "alpaca.market-data-stream-url",
                properties.getMarketDataStreamUrl(),
                MARKET_DATA_HOSTS,
                "wss",
                mockHosts);
        if (isBlank(properties.getKeyId())) {
            problems.add("alpaca.key-id is not set");
        }
        if (isBlank(properties.getSecretKey())) {
            problems.add("alpaca.secret-key is not set");
        }
        if (!problems.isEmpty()) {
            throw new AlpacaLiveEndpointException(
                    "Invalid Alpaca configuration (only paper trading and market data are allowed): "
                            + String.join("; ", problems));
        }
    }

    private static void checkEndpoint(
            List<String> problems,
            String property,
            URI uri,
            Set<String> allowedAlpacaHosts,
            String alpacaScheme,
            Set<String> mockHosts) {
        String host = uri.getHost();
        if (host == null) {
            problems.add(property + " has no host");
            return;
        }
        if (uri.getRawUserInfo() != null) {
            problems.add(property + " must not contain user info");
        }
        host = stripBrackets(host.toLowerCase(Locale.ROOT));
        if (isAlpacaHost(host)) {
            if (!allowedAlpacaHosts.contains(host)) {
                problems.add(property + " points to " + host + ", allowed Alpaca hosts are "
                        + String.join(", ", allowedAlpacaHosts.stream().sorted().toList()));
            } else if (!alpacaScheme.equalsIgnoreCase(String.valueOf(uri.getScheme()))) {
                problems.add(property + " must use " + alpacaScheme + "://");
            }
        } else if (!mockHosts.contains(host)) {
            problems.add(property + " points to " + host + ", which is neither an allowed Alpaca host"
                    + " nor listed in alpaca.mock-hosts");
        }
    }

    private static boolean isAlpacaHost(String host) {
        String bare = host.endsWith(".") ? host.substring(0, host.length() - 1) : host;
        return bare.equals(ALPACA_DOMAIN) || bare.endsWith("." + ALPACA_DOMAIN);
    }

    private static Set<String> lowerCase(List<String> hosts) {
        Set<String> result = new HashSet<>();
        for (String host : hosts) {
            String normalized = stripBrackets(host.trim().toLowerCase(Locale.ROOT));
            // A mock host can never stand for an Alpaca host.
            if (!isAlpacaHost(normalized)) {
                result.add(normalized);
            }
        }
        return result;
    }

    private static String stripBrackets(String host) {
        return host.startsWith("[") && host.endsWith("]") ? host.substring(1, host.length() - 1) : host;
    }

    private static boolean isBlank(@Nullable String value) {
        return value == null || value.isBlank();
    }
}
