package com.cryptotrading.alpaca.client;

import com.cryptotrading.alpaca.error.AlpacaNotFoundException;
import com.cryptotrading.alpaca.error.AlpacaRateLimitedException;
import com.cryptotrading.alpaca.error.AlpacaRejectedException;
import com.cryptotrading.alpaca.error.AlpacaUnavailableException;
import com.cryptotrading.alpaca.ratelimit.AlpacaRateLimiter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.web.client.RestClient;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Maps error responses: 404 → {@link AlpacaNotFoundException}, 429 → {@link AlpacaRateLimitedException},
 * other 4xx → {@link AlpacaRejectedException}, 5xx → {@link AlpacaUnavailableException}. Alpaca's body
 * {@code {"code": 42210000, "message": "..."}} is read when present. A 429 also freezes the global token
 * bucket (design.md 5.6).
 */
final class AlpacaErrorHandler implements RestClient.ResponseSpec.ErrorHandler {

    /** Longest error body kept in a message. */
    private static final int MAX_BODY = 500;

    private static final Logger log = LoggerFactory.getLogger(AlpacaErrorHandler.class);

    private final JsonMapper mapper;
    private final @Nullable AlpacaRateLimiter rateLimiter;

    AlpacaErrorHandler(JsonMapper mapper, @Nullable AlpacaRateLimiter rateLimiter) {
        this.mapper = mapper;
        this.rateLimiter = rateLimiter;
    }

    @Override
    public void handle(HttpRequest request, ClientHttpResponse response) throws IOException {
        int status = response.getStatusCode().value();
        String target = request.getMethod() + " " + request.getURI().getRawPath();
        String body = new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8);
        Long code = null;
        String message = null;
        try {
            JsonNode json = mapper.readTree(body);
            if (json != null && json.isObject()) {
                code = json.path("code").canConvertToLong() ? json.path("code").asLong() : null;
                message = text(json.get("message"));
            }
        } catch (JacksonException ignored) {
            // not JSON: keep the raw body below
        }
        if (message == null && !body.isBlank()) {
            message = body.length() > MAX_BODY ? body.substring(0, MAX_BODY) + "..." : body.strip();
        }
        if (status == 404) {
            throw new AlpacaNotFoundException(target, code, message);
        }
        if (status == 429) {
            freezeGlobalBucket();
            throw new AlpacaRateLimitedException(target, code, message);
        }
        if (status >= 500) {
            throw new AlpacaUnavailableException(
                    "Alpaca failed " + target + ": HTTP " + status + (message == null ? "" : ", " + message));
        }
        throw new AlpacaRejectedException(target, status, code, message);
    }

    /** A failure here (e.g. Redis down) must not hide the 429 from the caller. */
    private void freezeGlobalBucket() {
        AlpacaRateLimiter limiter = rateLimiter;
        if (limiter == null) {
            return;
        }
        try {
            limiter.onRateLimited();
        } catch (RuntimeException e) {
            log.warn("Could not freeze the Alpaca rate limit bucket after a 429", e);
        }
    }

    private static @Nullable String text(@Nullable JsonNode node) {
        return node == null || node.isNull() ? null : node.asString();
    }
}
