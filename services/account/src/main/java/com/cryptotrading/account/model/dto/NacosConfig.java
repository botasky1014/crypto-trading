package com.cryptotrading.account.model.dto;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/** A config as Nacos stores it. */
public record NacosConfig(
        String dataId, String content, String md5, @Nullable Instant modifiedAt) {}
