package com.cryptotrading.alpacamock.model.dto;

import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Faults of {@code /admin/faults}. A POST replaces the whole set: fields left out are off ({@link FaultRequest}).
 *
 * @param rate429 share of REST requests (0 to 1) answered with 429
 * @param delayMs fixed delay before every REST response
 * @param dropRate share of trade updates that are never sent
 * @param duplicateRate share of trade updates that are sent twice
 * @param reorderRate share of trade updates that are held back and sent after the next one
 * @param rejectRate share of new orders ({@code POST /v2/orders}) rejected with 403 instead of being accepted
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record FaultSettings(
        double rate429, long delayMs, double dropRate, double duplicateRate, double reorderRate, double rejectRate) {

    public static final FaultSettings NONE = new FaultSettings(0, 0, 0, 0, 0, 0);
}
