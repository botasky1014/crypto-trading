package com.cryptotrading.alpacamock.model.dto;

import org.jspecify.annotations.Nullable;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/** Body of {@code POST /admin/faults}: every field is optional, a missing one means off (see {@link FaultSettings}). */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record FaultRequest(
        @Nullable Double rate429,
        @Nullable Long delayMs,
        @Nullable Double dropRate,
        @Nullable Double duplicateRate,
        @Nullable Double reorderRate,
        @Nullable Double rejectRate) {

    public FaultSettings toSettings() {
        return new FaultSettings(
                rate429 == null ? 0 : rate429,
                delayMs == null ? 0 : delayMs,
                dropRate == null ? 0 : dropRate,
                duplicateRate == null ? 0 : duplicateRate,
                reorderRate == null ? 0 : reorderRate,
                rejectRate == null ? 0 : rejectRate);
    }
}
