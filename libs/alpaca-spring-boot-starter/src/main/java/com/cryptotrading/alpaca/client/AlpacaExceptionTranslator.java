package com.cryptotrading.alpaca.client;

import com.cryptotrading.alpaca.error.AlpacaException;
import com.cryptotrading.alpaca.error.AlpacaUnavailableException;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.jspecify.annotations.Nullable;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;

/**
 * Turns the remaining {@link RestClientException}s into Alpaca exceptions, so callers only handle
 * {@link AlpacaException}: I/O errors and timeouts become {@link AlpacaUnavailableException}, anything
 * else (e.g. an unreadable response) a plain {@link AlpacaException}.
 */
final class AlpacaExceptionTranslator implements MethodInterceptor {

    private final String api;

    AlpacaExceptionTranslator(String api) {
        this.api = api;
    }

    @Override
    public @Nullable Object invoke(MethodInvocation invocation) throws Throwable {
        try {
            return invocation.proceed();
        } catch (AlpacaException e) {
            throw e;
        } catch (ResourceAccessException e) {
            throw new AlpacaUnavailableException(
                    "Alpaca not reachable (" + call(invocation) + "): " + e.getMostSpecificCause(), e);
        } catch (RestClientException e) {
            throw new AlpacaException("Unexpected Alpaca response (" + call(invocation) + "): " + e.getMessage(), e);
        }
    }

    private String call(MethodInvocation invocation) {
        return api + "." + invocation.getMethod().getName();
    }
}
