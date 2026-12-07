package com.cryptotrading.alpacamock.service.impl;

import com.cryptotrading.alpacamock.model.dto.FaultSettings;
import com.cryptotrading.alpacamock.service.FaultService;
import com.cryptotrading.alpacamock.service.MockApiException;
import java.util.concurrent.ThreadLocalRandom;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** Holds the current faults; a rate of 0 never and 1 always applies, so tests can be deterministic. */
@Service
public class FaultServiceImpl implements FaultService {

    private static final Logger log = LoggerFactory.getLogger(FaultServiceImpl.class);

    private volatile FaultSettings settings = FaultSettings.NONE;

    @Override
    public FaultSettings settings() {
        return settings;
    }

    @Override
    public FaultSettings update(FaultSettings requested) {
        checkRate("rate429", requested.rate429());
        checkRate("drop_rate", requested.dropRate());
        checkRate("duplicate_rate", requested.duplicateRate());
        checkRate("reorder_rate", requested.reorderRate());
        checkRate("reject_rate", requested.rejectRate());
        if (requested.delayMs() < 0 || requested.delayMs() > 60_000) {
            throw MockApiException.badRequest("delay_ms must be between 0 and 60000");
        }
        settings = requested;
        log.info("Faults set to {}", requested);
        return requested;
    }

    @Override
    public void clear() {
        settings = FaultSettings.NONE;
    }

    @Override
    public boolean nextRequestRateLimited() {
        double rate = settings.rate429();
        return rate > 0 && draw() < rate;
    }

    @Override
    public boolean nextOrderRejected() {
        double rate = settings.rejectRate();
        return rate > 0 && draw() < rate;
    }

    @Override
    public double draw() {
        return ThreadLocalRandom.current().nextDouble();
    }

    private static void checkRate(String name, double rate) {
        if (!(rate >= 0 && rate <= 1)) {
            throw MockApiException.badRequest(name + " must be between 0 and 1");
        }
    }
}
