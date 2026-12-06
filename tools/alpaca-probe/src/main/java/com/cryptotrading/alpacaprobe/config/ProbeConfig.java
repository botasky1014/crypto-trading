package com.cryptotrading.alpacaprobe.config;

import org.jline.utils.AttributedString;
import org.jline.utils.AttributedStyle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.shell.jline.PromptProvider;

@Configuration(proxyBeanMethods = false)
public class ProbeConfig {

    /** Fails the startup for anything but paper or mock. */
    @Bean
    ProbeTarget probeTarget(Environment environment) {
        return ProbeTarget.parse(environment.getProperty(ProbeTarget.PROPERTY, ProbeTarget.MOCK.value()));
    }

    /** {@code probe:mock>} or a red {@code probe:PAPER>}, so the real paper account is never mistaken for the mock. */
    @Bean
    PromptProvider promptProvider(ProbeTarget target) {
        AttributedString prompt = target == ProbeTarget.PAPER
                ? new AttributedString(
                        "probe:PAPER> ",
                        AttributedStyle.DEFAULT.foreground(AttributedStyle.RED).bold())
                : new AttributedString("probe:mock> ");
        return () -> prompt;
    }
}
