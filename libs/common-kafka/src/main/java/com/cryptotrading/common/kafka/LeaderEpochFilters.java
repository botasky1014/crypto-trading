package com.cryptotrading.common.kafka;

/**
 * Bean {@value #BEAN_NAME}: hands every listener its own {@link LeaderEpochFilter} (see there why one per consumer).
 * Used through {@link LeaderEpochFilter#FOR_LISTENER}.
 */
public class LeaderEpochFilters {

    public static final String BEAN_NAME = "leaderEpochFilters";

    public LeaderEpochFilter newFilter() {
        return new LeaderEpochFilter();
    }
}
