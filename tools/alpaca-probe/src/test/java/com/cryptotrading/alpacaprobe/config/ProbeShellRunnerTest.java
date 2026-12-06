package com.cryptotrading.alpacaprobe.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import org.junit.jupiter.api.Test;

class ProbeShellRunnerTest {

    @Test
    void leadingSpringPropertiesAreNotPartOfTheCommand() {
        assertThat(ProbeShellRunner.commandWords(new String[] {"--target=paper", "--x=1"}))
                .isEmpty();
        assertThat(ProbeShellRunner.commandWords(
                        new String[] {"--target=mock", "order-market", "BTC/USD", "buy", "--qty=0.1"}))
                .containsExactly("order-market", "BTC/USD", "buy", "--qty=0.1");
        assertThat(ProbeShellRunner.commandWords(new String[] {"account"})).containsExactly("account");
    }

    @Test
    void errorMessagesIncludeTheCausesOnce() {
        Exception error = new IllegalStateException(
                "Unable to execute command account", new UncheckedIOException("io", new IOException("refused")));
        assertThat(ProbeShellRunner.messages(error)).isEqualTo("Unable to execute command account: io: refused");
        assertThat(ProbeShellRunner.messages(new IllegalStateException())).isEqualTo("IllegalStateException");
    }
}
