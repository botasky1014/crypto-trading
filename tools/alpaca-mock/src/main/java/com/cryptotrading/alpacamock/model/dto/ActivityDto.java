package com.cryptotrading.alpacamock.model.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.time.LocalDate;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * An account activity: a trade activity ({@code FILL}) or a non-trade activity ({@code CFEE}). The two kinds
 * have different fields in Alpaca; fields that do not belong to the kind are left out.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ActivityDto(
        String id,
        String activityType,
        @Nullable Instant transactionTime,
        @Nullable LocalDate date,
        @Nullable String type,
        @Nullable String symbol,
        @Nullable String side,
        @Nullable String qty,
        @Nullable String price,
        @Nullable String cumQty,
        @Nullable String leavesQty,
        @Nullable String orderId,
        @Nullable String orderStatus,
        @Nullable String netAmount,
        @Nullable String description,
        @Nullable String status) {}
