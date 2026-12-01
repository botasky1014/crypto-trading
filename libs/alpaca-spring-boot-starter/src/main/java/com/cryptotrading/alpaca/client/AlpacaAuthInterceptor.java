package com.cryptotrading.alpaca.client;

import com.cryptotrading.alpaca.config.AlpacaProperties;
import java.io.IOException;
import java.util.Objects;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;

/** Adds the API key headers to every request. The values are never logged. */
final class AlpacaAuthInterceptor implements ClientHttpRequestInterceptor {

    static final String KEY_ID_HEADER = "APCA-API-KEY-ID";
    static final String SECRET_KEY_HEADER = "APCA-API-SECRET-KEY";

    private final AlpacaProperties properties;

    AlpacaAuthInterceptor(AlpacaProperties properties) {
        this.properties = properties;
    }

    @Override
    public ClientHttpResponse intercept(HttpRequest request, byte[] body, ClientHttpRequestExecution execution)
            throws IOException {
        HttpHeaders headers = request.getHeaders();
        headers.set(KEY_ID_HEADER, Objects.requireNonNullElse(properties.getKeyId(), ""));
        headers.set(SECRET_KEY_HEADER, Objects.requireNonNullElse(properties.getSecretKey(), ""));
        return execution.execute(request, body);
    }
}
