package com.cryptotrading.common.web.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** A service opens paths of its own with {@code crypto-trading.security.anonymous-paths}. */
@SpringBootTest(properties = "crypto-trading.security.anonymous-paths=/sample/quote")
@AutoConfigureMockMvc
class ExtraAnonymousPathsTest {

    @Autowired
    MockMvcTester mvc;

    @Test
    void listedPathIsAnonymous() {
        assertThat(mvc.get().uri("/sample/quote").exchange()).hasStatusOk();
    }

    @Test
    void otherPathsStillNeedAToken() {
        assertThat(mvc.get().uri("/api/me").exchange()).hasStatus(401);
        assertThat(mvc.get().uri("/sample/business-error").exchange()).hasStatus(401);
    }
}
