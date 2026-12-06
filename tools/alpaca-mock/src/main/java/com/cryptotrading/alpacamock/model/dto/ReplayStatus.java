package com.cryptotrading.alpacamock.model.dto;

import org.jspecify.annotations.Nullable;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/** {@code GET /admin/replay}. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record ReplayStatus(
        boolean enabled,
        boolean running,
        String file,
        double speed,
        long linesReplayed,
        int loopsCompleted,
        @Nullable String lastError) {}
