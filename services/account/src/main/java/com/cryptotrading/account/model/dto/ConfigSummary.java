package com.cryptotrading.account.model.dto;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * A managed business config in the list of {@code GET /api/admin/configs}; {@code md5} and {@code modifiedAt} are
 * null while it does not exist in Nacos yet.
 */
public record ConfigSummary(
        String dataId,
        boolean exists,
        @Nullable String md5,
        @Nullable Instant modifiedAt) {}
