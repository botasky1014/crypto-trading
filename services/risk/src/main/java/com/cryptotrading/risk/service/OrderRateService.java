package com.cryptotrading.risk.service;

/** Per-user order counter for R05 (Redis {@code risk:cnt:{userId}:{minute}}). */
public interface OrderRateService {

    /**
     * Counts one order of the user and returns the user's orders in the sliding minute ending now, this one
     * included. The window is approximated from the current and the previous minute's counters: the previous
     * count is weighted by the part of it that still lies inside the window.
     */
    long recordAndCount(String userId);
}
