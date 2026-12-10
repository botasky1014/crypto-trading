package com.cryptotrading.common.observability.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/** Account metrics of design.md 9.3, reported by account: {@code account_provision_total{result}}. */
public final class AccountMetrics {

    public static final String PROVISION = "account.provision";
    /** Registered users (user profiles), read from the database (P8-T06); every instance reports it, take max. */
    public static final String USERS_REGISTERED = "account.users.registered";

    /** ledger allocated the opening funds. */
    public static final String FUNDED = "funded";
    /** PLATFORM was short of USD (counted when first seen for the user). */
    public static final String INSUFFICIENT_PLATFORM_FUNDS = "insufficient_platform_funds";
    /** The ledger call failed; retried on the next visit. */
    public static final String ERROR = "error";

    public static final List<String> PROVISION_RESULTS = List.of(FUNDED, INSUFFICIENT_PLATFORM_FUNDS, ERROR);

    private final Map<String, Counter> provisions = new ConcurrentHashMap<>();
    private final AtomicLong registeredUsers = new AtomicLong();

    public AccountMetrics(MeterRegistry registry) {
        for (String result : PROVISION_RESULTS) {
            provisions.put(
                    result,
                    Counter.builder(PROVISION)
                            .description(
                                    "Account openings by outcome (ledger allocated, PLATFORM short of USD, ledger failed)")
                            .tag("result", result)
                            .register(registry));
        }
        Gauge.builder(USERS_REGISTERED, registeredUsers, AtomicLong::get)
                .description("Registered users (user profiles)")
                .register(registry);
    }

    /** The number of user profiles, refreshed from the database. One facade per service (the gauge). */
    public void registeredUsers(long count) {
        registeredUsers.set(count);
    }

    /** One of {@link #PROVISION_RESULTS}. */
    public void provision(String result) {
        Counter counter = provisions.get(result);
        if (counter == null) {
            throw new IllegalArgumentException("Unknown result of " + PROVISION + ": " + result);
        }
        counter.increment();
    }
}
