package com.cryptotrading.alpaca.client;

import com.cryptotrading.alpaca.error.AlpacaCircuitOpenException;
import com.cryptotrading.alpaca.error.AlpacaRateLimitedException;
import com.cryptotrading.alpaca.error.AlpacaUnavailableException;
import com.cryptotrading.alpaca.model.trading.PlaceOrderRequest;
import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.retry.Retry;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.function.Supplier;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.jspecify.annotations.Nullable;

/**
 * Bulkhead → retry → circuit breaker → HTTP call, for one Alpaca API (design.md 5.3.4, 5.6):
 *
 * <ul>
 *   <li>queries and cancels (idempotent) go to the query target and are retried on 429, 5xx, I/O errors
 *       and timeouts;
 *   <li>{@code placeOrder} goes to the order target (longer timeout) and is retried only on 429, and only
 *       with a {@code client_order_id}: after a timeout or 5xx the order may exist, so the caller marks it
 *       UNKNOWN and looks it up by {@code client_order_id} instead of sending it again;
 *   <li>the breaker records only unavailability (5xx, I/O errors, timeouts); an open breaker fails fast
 *       with {@link AlpacaCircuitOpenException}, which is not retried;
 *   <li>a full bulkhead fails with {@link AlpacaUnavailableException}.
 * </ul>
 */
final class AlpacaResilienceInterceptor implements MethodInterceptor {

    private final Object queryTarget;
    private final Object orderTarget;
    private final Bulkhead bulkhead;
    private final CircuitBreaker circuitBreaker;
    private final Retry queryRetry;
    private final Retry orderRetry;

    AlpacaResilienceInterceptor(
            Object queryTarget,
            Object orderTarget,
            Bulkhead bulkhead,
            CircuitBreaker circuitBreaker,
            Retry queryRetry,
            Retry orderRetry) {
        this.queryTarget = queryTarget;
        this.orderTarget = orderTarget;
        this.bulkhead = bulkhead;
        this.circuitBreaker = circuitBreaker;
        this.queryRetry = queryRetry;
        this.orderRetry = orderRetry;
    }

    /** Counted as failures by the circuit breaker: Alpaca unavailable (5xx, I/O errors, timeouts). */
    static boolean recordedAsFailure(Throwable failure) {
        return failure instanceof AlpacaUnavailableException && !(failure instanceof AlpacaCircuitOpenException);
    }

    /** Retried after these failures: queries and cancels. */
    static boolean retryableQueryFailure(Throwable failure) {
        return failure instanceof AlpacaRateLimitedException
                || (failure instanceof AlpacaUnavailableException && !(failure instanceof AlpacaCircuitOpenException));
    }

    /** Retried after these failures: orders with a client_order_id (Alpaca did not take the request). */
    static boolean retryableOrderFailure(Throwable failure) {
        return failure instanceof AlpacaRateLimitedException;
    }

    @Override
    public @Nullable Object invoke(MethodInvocation invocation) throws Throwable {
        Method method = invocation.getMethod();
        @Nullable Object[] arguments = invocation.getArguments();
        boolean placeOrder = method.getName().equals("placeOrder");
        boolean cancelOrder = method.getName().equals("cancelOrder");
        Object target = placeOrder || cancelOrder ? orderTarget : queryTarget;

        Supplier<@Nullable Object> call = () -> invokeOn(target, method, arguments);
        Supplier<@Nullable Object> guarded = circuitBreaker.decorateSupplier(call);
        Supplier<@Nullable Object> attempt = () -> {
            try {
                return guarded.get();
            } catch (CallNotPermittedException e) {
                throw new AlpacaCircuitOpenException(
                        "Alpaca circuit breaker " + circuitBreaker.getName() + " is open; " + method.getName()
                                + " was not sent",
                        e);
            }
        };
        Supplier<@Nullable Object> retried;
        if (placeOrder) {
            retried = hasClientOrderId(arguments) ? Retry.decorateSupplier(orderRetry, attempt) : attempt;
        } else {
            retried = Retry.decorateSupplier(queryRetry, attempt);
        }
        try {
            return Bulkhead.decorateSupplier(bulkhead, retried).get();
        } catch (BulkheadFullException e) {
            throw new AlpacaUnavailableException(
                    "Too many concurrent Alpaca calls (bulkhead " + bulkhead.getName() + "); " + method.getName()
                            + " was not sent",
                    e);
        }
    }

    private static boolean hasClientOrderId(@Nullable Object[] arguments) {
        // The request itself rejects a blank client_order_id.
        return arguments.length == 1
                && arguments[0] instanceof PlaceOrderRequest request
                && request.clientOrderId() != null;
    }

    private static @Nullable Object invokeOn(Object target, Method method, @Nullable Object[] arguments) {
        try {
            return method.invoke(target, arguments);
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (e.getCause() instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException(e.getCause());
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }
}
