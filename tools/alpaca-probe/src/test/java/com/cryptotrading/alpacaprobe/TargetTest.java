package com.cryptotrading.alpacaprobe;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cryptotrading.alpaca.config.AlpacaProperties;
import com.cryptotrading.alpacaprobe.config.ProbeTarget;
import java.net.URI;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * {@code --target} picks the endpoints. The paper target needs Vault and is tested in integrationTest
 * ({@code PaperTargetTest}). These contexts run no command, so nothing connects anywhere.
 */
class TargetTest {

    private static final String[] NO_SHELL = {"--spring.shell.interactive.enabled=false"};

    @Test
    void mockIsTheDefault() {
        try (ConfigurableApplicationContext context = start()) {
            assertThat(context.getBean(ProbeTarget.class)).isEqualTo(ProbeTarget.MOCK);
            AlpacaProperties properties = context.getBean(AlpacaProperties.class);
            assertThat(properties.getTradingUrl()).isEqualTo(URI.create("http://localhost:8099"));
            assertThat(properties.getMarketDataStreamUrl())
                    .isEqualTo(URI.create("ws://localhost:8098/v1beta3/crypto/us"));
        }
    }

    @Test
    void anyOtherTargetIsRejected() {
        assertThatThrownBy(() -> start("--target=live"))
                .rootCause()
                .hasMessage("--target must be paper or mock, got 'live'");
    }

    private static ConfigurableApplicationContext start(String... args) {
        String[] all = new String[args.length + NO_SHELL.length];
        System.arraycopy(args, 0, all, 0, args.length);
        System.arraycopy(NO_SHELL, 0, all, args.length, NO_SHELL.length);
        return new SpringApplicationBuilder(AlpacaProbeApplication.class).run(all);
    }
}
