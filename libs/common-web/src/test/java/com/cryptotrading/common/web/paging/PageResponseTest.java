package com.cryptotrading.common.web.paging;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class PageResponseTest {

    @Test
    void pagesRoundUp() {
        assertThat(new PageResponse<>(List.of(), 1, 20, 0).pages()).isZero();
        assertThat(new PageResponse<>(List.of(), 1, 20, 20).pages()).isEqualTo(1);
        assertThat(new PageResponse<>(List.of(), 1, 20, 21).pages()).isEqualTo(2);
    }

    @Test
    void mapKeepsThePaging() {
        PageResponse<String> page = new PageResponse<>(List.of(1, 2), 2, 2, 5).map(i -> "#" + i);

        assertThat(page).isEqualTo(new PageResponse<>(List.of("#1", "#2"), 2, 2, 5));
    }
}
