package com.cryptotrading.alpacamock.service;

import com.cryptotrading.alpacamock.model.dto.FaultSettings;

/** Fault injection settings ({@code /admin/faults}). */
public interface FaultService {

    FaultSettings settings();

    /** Replaces the settings; rates must be in [0, 1], the delay must not be negative. */
    FaultSettings update(FaultSettings settings);

    void clear();

    /** Draws whether this new order is rejected ({@code reject_rate}). */
    boolean nextOrderRejected();

    /** Draws whether this REST request gets a 429. */
    boolean nextRequestRateLimited();

    /** Draws a uniformly distributed number in [0, 1) for a rate check. */
    double draw();
}
