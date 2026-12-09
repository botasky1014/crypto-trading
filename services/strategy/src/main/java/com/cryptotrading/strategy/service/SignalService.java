package com.cryptotrading.strategy.service;

import com.cryptotrading.strategy.model.dto.RunningInstance;
import com.cryptotrading.strategy.model.dto.SignalDraft;

/** Signals of running instances (design.md 5.7.2, P7-T06; the order executor follows in P7-T09). */
public interface SignalService {

    /**
     * Stores the signal under {@code id} unless it exists.
     *
     * @return true when it was new
     */
    boolean record(RunningInstance instance, String id, SignalDraft signal);
}
