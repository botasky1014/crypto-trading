package com.cryptotrading.strategy.service;

import com.cryptotrading.strategy.model.dto.RunningInstance;
import java.util.List;

/** What the scheduler runs (design.md 5.7.2, P7-T05). */
public interface StrategyRuntimeService {

    /** Every RUNNING instance of every user, in id order. */
    List<RunningInstance> running();
}
