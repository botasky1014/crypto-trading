package com.cryptotrading.api.strategy;

/**
 * Result of pausing a user's strategies.
 *
 * @param paused instances that were running and are paused now (0 when none was running)
 */
public record PauseAllResponse(int paused) {}
