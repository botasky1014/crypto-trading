package com.cryptotrading.alpaca.client;

import com.cryptotrading.alpaca.error.AlpacaNotFoundException;
import com.cryptotrading.alpaca.error.AlpacaRateLimitedException;
import com.cryptotrading.alpaca.error.AlpacaRejectedException;
import com.cryptotrading.alpaca.error.AlpacaUnavailableException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.web.client.RestClient;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Maps error responses: 404 → {@link AlpacaNotFoundException}, 429 → {@link AlpacaRateLimitedException},
 * other 4xx → {@link AlpacaRejectedException}, 5xx → {@link AlpacaUnavailableException}. Alpaca's body
 * {@code {"code": 42210000, "message": "..."}} is read when present.
 */
final class AlpacaErrorHandler implements RestClient.ResponseSpec.ErrorHandler {

    /** Longest error body kept in a message. */
    private static final int MAX_BODY = 500;

    private final JsonMapper mapper;

    AlpacaErrorHandler(JsonMapper mapper) {
        this.mapper = mapper;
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
            throw new AlpacaRateLimitedException(target, code, message);
        }
        if (status >= 500) {
            throw new AlpacaUnavailableException(
                    "Alpaca failed " + target + ": HTTP " + status + (message == null ? "" : ", " + message));
        }
        throw new AlpacaRejectedException(target, status, code, message);
    }

    private static @Nullable String text(@Nullable JsonNode node) {
        return node == null || node.isNull() ? null : node.asString();
    }
}
