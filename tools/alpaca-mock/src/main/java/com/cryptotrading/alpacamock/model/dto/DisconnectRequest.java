package com.cryptotrading.alpacamock.model.dto;

import com.cryptotrading.alpacamock.model.enums.StreamName;
import org.jspecify.annotations.Nullable;

/** {@code POST /admin/faults/disconnect}: which stream connections to close (default all). */
public record DisconnectRequest(@Nullable StreamName stream) {}
