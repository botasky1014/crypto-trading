package com.cryptotrading.common.web.paging;

import java.util.List;
import java.util.function.Function;

/**
 * One page of a list (P4-T07, decided 2026-12-07): {@code page} is 1-based, {@code size} the requested page size,
 * {@code total} the number of items over all pages. Request parameters {@code page} (default 1) and {@code size}
 * (default {@value #DEFAULT_SIZE}, at most {@value #MAX_SIZE}).
 */
public record PageResponse<T>(List<T> items, long page, long size, long total) {

    public static final int DEFAULT_SIZE = 20;
    public static final int MAX_SIZE = 100;

    public PageResponse {
        items = List.copyOf(items);
    }

    /** The same page with every item converted. */
    public <R> PageResponse<R> map(Function<? super T, ? extends R> converter) {
        return new PageResponse<>(items.stream().<R>map(converter).toList(), page, size, total);
    }

    /** Number of pages (0 when there are no items). */
    public long pages() {
        return size == 0 ? 0 : (total + size - 1) / size;
    }
}
