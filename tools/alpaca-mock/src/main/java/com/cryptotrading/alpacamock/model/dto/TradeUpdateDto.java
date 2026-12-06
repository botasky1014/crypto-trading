package com.cryptotrading.alpacamock.model.dto;

import com.cryptotrading.alpacamock.model.enums.TradeEvent;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * {@code data} of a {@code trade_updates} message. {@code price}, {@code qty}, {@code position_qty} and
 * {@code execution_id} are only present on fills; the order is the state after the event.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
@JsonInclude(JsonInclude.Include.NON_NULL)
public record TradeUpdateDto(
        TradeEvent event,
        @Nullable String executionId,
        OrderDto order,
        Instant timestamp,
        @Nullable String price,
        @Nullable String qty,
        @Nullable String positionQty) {}
