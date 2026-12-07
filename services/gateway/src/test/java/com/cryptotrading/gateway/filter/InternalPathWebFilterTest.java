package com.cryptotrading.gateway.filter;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class InternalPathWebFilterTest {

    @ParameterizedTest
    @ValueSource(strings = {"/internal", "/internal/", "/internal/freezes/1", "//internal/x", "/internal//x"})
    void internalPathsAreRecognized(String path) {
        assertThat(InternalPathWebFilter.isInternal(path)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/me", "/internals", "/api/internal/x", "/", "/api-docs/ledger"})
    void otherPathsPass(String path) {
        assertThat(InternalPathWebFilter.isInternal(path)).isFalse();
    }
}
