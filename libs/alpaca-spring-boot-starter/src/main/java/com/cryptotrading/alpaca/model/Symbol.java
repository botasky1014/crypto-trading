package com.cryptotrading.alpaca.model;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/**
 * A crypto trading pair such as {@code BTC/USD} (design.md 2.1).
 *
 * <p>Three spellings of the same pair:
 *
 * <ul>
 *   <li>Alpaca format {@link #value()}: {@code BTC/USD}, used in Alpaca requests, messages and events;
 *   <li>path format {@link #toPath()}: {@code BTC-USD}, used in our own URL paths (design.md 7);
 *   <li>URL-encoded {@link #toUrlEncoded()}: {@code BTC%2FUSD}, for an Alpaca value inside a URL
 *       (path segment or query parameter).
 * </ul>
 *
 * Asset codes are upper-case letters and digits; parsing is strict (no trimming or case folding).
 */
public record Symbol(String base, String quote) {

    private static final Pattern ASSET = Pattern.compile("[A-Z0-9]{1,16}");
    private static final char ALPACA_SEPARATOR = '/';
    private static final char PATH_SEPARATOR = '-';

    public Symbol {
        requireAsset(base, "base");
        requireAsset(quote, "quote");
    }

    /** Parses the Alpaca format, e.g. {@code BTC/USD}. */
    public static Symbol parse(String value) {
        return split(value, ALPACA_SEPARATOR);
    }

    /** Parses the path format, e.g. {@code BTC-USD}. */
    public static Symbol fromPath(String path) {
        return split(path, PATH_SEPARATOR);
    }

    /** Parses a URL-encoded Alpaca value, e.g. {@code BTC%2FUSD}. */
    public static Symbol fromUrlEncoded(String encoded) {
        return parse(URLDecoder.decode(encoded, StandardCharsets.UTF_8));
    }

    /** Alpaca format, e.g. {@code BTC/USD}. */
    public String value() {
        return base + ALPACA_SEPARATOR + quote;
    }

    /** Path format, e.g. {@code BTC-USD}. */
    public String toPath() {
        return base + PATH_SEPARATOR + quote;
    }

    /** URL-encoded Alpaca format, e.g. {@code BTC%2FUSD}. */
    public String toUrlEncoded() {
        return URLEncoder.encode(value(), StandardCharsets.UTF_8);
    }

    @Override
    public String toString() {
        return value();
    }

    private static Symbol split(String text, char separator) {
        int index = text.indexOf(separator);
        if (index < 0 || index != text.lastIndexOf(separator)) {
            throw new IllegalArgumentException(
                    "Invalid symbol '" + text + "': expected BASE" + separator + "QUOTE, e.g. BTC" + separator + "USD");
        }
        return new Symbol(text.substring(0, index), text.substring(index + 1));
    }

    private static void requireAsset(String asset, String part) {
        if (!ASSET.matcher(asset).matches()) {
            throw new IllegalArgumentException(
                    "Invalid " + part + " asset '" + asset + "': expected upper-case letters and digits");
        }
    }
}
