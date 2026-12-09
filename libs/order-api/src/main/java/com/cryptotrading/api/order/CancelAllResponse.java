package com.cryptotrading.api.order;

/**
 * Result of {@code POST /internal/users/{userId}/cancel-all}.
 *
 * @param openOrders orders of the user that are not final yet (including the ones whose cancel was just requested)
 * @param cancelRequested orders this call moved to CANCEL_REQUESTED
 */
public record CancelAllResponse(int openOrders, int cancelRequested) {}
