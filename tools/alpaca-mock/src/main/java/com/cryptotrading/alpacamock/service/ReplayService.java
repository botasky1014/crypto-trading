package com.cryptotrading.alpacamock.service;

import com.cryptotrading.alpacamock.model.dto.ReplayStatus;

/** Replays the market data recording into the exchange and the market data stream. */
public interface ReplayService {

    ReplayStatus status();

    /** Starts again from the first line (after {@code /admin/reset}); does nothing when replay is off. */
    void restart();
}
