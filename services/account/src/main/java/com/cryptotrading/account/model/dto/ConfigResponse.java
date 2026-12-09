package com.cryptotrading.account.model.dto;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * A managed business config. A config that does not exist yet has {@code content}, {@code md5} and {@code
 * modifiedAt} null; it is created by a PUT without {@code md5}. To change an existing config, send back the {@code
 * md5} that was read.
 */
public record ConfigResponse(
        String dataId,
        @Nullable String content,
        @Nullable String md5,
        @Nullable Instant modifiedAt) {}
