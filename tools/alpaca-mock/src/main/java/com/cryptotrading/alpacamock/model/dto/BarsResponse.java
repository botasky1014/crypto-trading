package com.cryptotrading.alpacamock.model.dto;

import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/** {@code GET /v1beta3/crypto/us/bars}. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record BarsResponse(
        Map<String, List<BarDto>> bars, @Nullable String nextPageToken) {}
