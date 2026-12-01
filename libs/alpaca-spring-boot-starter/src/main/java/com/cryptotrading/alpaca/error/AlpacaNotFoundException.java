package com.cryptotrading.alpaca.error;

import org.jspecify.annotations.Nullable;

/** HTTP 404: the order / asset does not exist (for example an unknown {@code client_order_id}). */
public class AlpacaNotFoundException extends AlpacaRejectedException {

    private static final long serialVersionUID = 1L;

    public AlpacaNotFoundException(String request, @Nullable Long alpacaCode, @Nullable String alpacaMessage) {
        super(request, 404, alpacaCode, alpacaMessage);
    }
}
