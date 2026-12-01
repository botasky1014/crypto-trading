package com.cryptotrading.alpaca.error;

import org.jspecify.annotations.Nullable;

/**
 * Alpaca rejected the request (HTTP 4xx other than 429), e.g. 403 insufficient buying power or 422
 * invalid parameters / order not cancelable. Not worth retrying unchanged.
 */
public class AlpacaRejectedException extends AlpacaException {

    private static final long serialVersionUID = 1L;

    private final int httpStatus;
    private final @Nullable Long alpacaCode;
    private final @Nullable String alpacaMessage;

    public AlpacaRejectedException(
            String request, int httpStatus, @Nullable Long alpacaCode, @Nullable String alpacaMessage) {
        super(describe("Alpaca rejected", request, httpStatus, alpacaCode, alpacaMessage));
        this.httpStatus = httpStatus;
        this.alpacaCode = alpacaCode;
        this.alpacaMessage = alpacaMessage;
    }

    /** HTTP status, e.g. 403, 404, 422. */
    public int httpStatus() {
        return httpStatus;
    }

    /** Alpaca's error code from the body ({@code {"code": 42210000, "message": ...}}), if any. */
    public @Nullable Long alpacaCode() {
        return alpacaCode;
    }

    /** Alpaca's error message from the body, if any. */
    public @Nullable String alpacaMessage() {
        return alpacaMessage;
    }

    static String describe(
            String prefix, String request, int httpStatus, @Nullable Long alpacaCode, @Nullable String alpacaMessage) {
        StringBuilder text = new StringBuilder(prefix)
                .append(' ')
                .append(request)
                .append(": HTTP ")
                .append(httpStatus);
        if (alpacaCode != null) {
            text.append(", code ").append(alpacaCode);
        }
        if (alpacaMessage != null) {
            text.append(", ").append(alpacaMessage);
        }
        return text.toString();
    }
}
