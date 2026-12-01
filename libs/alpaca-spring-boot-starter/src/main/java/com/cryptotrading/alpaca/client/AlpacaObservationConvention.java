package com.cryptotrading.alpaca.client;

import com.cryptotrading.alpaca.AlpacaMetrics;
import io.micrometer.common.KeyValue;
import io.micrometer.common.KeyValues;
import java.util.regex.Pattern;
import org.springframework.http.client.observation.ClientRequestObservationContext;
import org.springframework.http.client.observation.DefaultClientRequestObservationConvention;

/**
 * Records every Alpaca call as {@code alpaca.http.requests} (Prometheus {@code alpaca_http_requests_seconds})
 * with the tags {@code endpoint} (method and URI template without host and query, e.g. {@code GET /v2/orders/{orderId}},
 * so Alpaca and alpaca-mock share the series) and
 * {@code status} (HTTP status, or {@code CLIENT_ERROR} without a response, e.g. on a timeout).
 */
final class AlpacaObservationConvention extends DefaultClientRequestObservationConvention {

    /** Scheme and authority of the base URL that RestClient puts in front of the template. */
    private static final Pattern BASE_URL = Pattern.compile("^[a-zA-Z][a-zA-Z0-9+.-]*://[^/]*");

    AlpacaObservationConvention() {
        super(AlpacaMetrics.HTTP_REQUESTS);
    }

    @Override
    public KeyValues getLowCardinalityKeyValues(ClientRequestObservationContext context) {
        String template = context.getUriTemplate();
        String method = context.getCarrier() == null
                ? "UNKNOWN"
                : context.getCarrier().getMethod().name();
        String path = template == null ? "none" : BASE_URL.matcher(template).replaceFirst("");
        int query = path.indexOf('?');
        if (query >= 0) {
            path = path.substring(0, query);
        }
        String endpoint = method + " " + path;
        return KeyValues.of(
                KeyValue.of(AlpacaMetrics.TAG_ENDPOINT, endpoint),
                KeyValue.of(AlpacaMetrics.TAG_STATUS, status(context).getValue()));
    }
}
