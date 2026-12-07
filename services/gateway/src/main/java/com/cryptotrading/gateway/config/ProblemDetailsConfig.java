package com.cryptotrading.gateway.config;

import com.cryptotrading.gateway.filter.InternalPathWebFilter;
import com.cryptotrading.gateway.problem.ProblemDetailsErrorWebExceptionHandler;
import com.cryptotrading.gateway.problem.ProblemDetailsWebFilter;
import com.cryptotrading.gateway.problem.ProblemDetailsWriter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import tools.jackson.databind.json.JsonMapper;

/** Every error the gateway returns itself is RFC 9457 Problem Details (design.md 7.1). */
@Configuration(proxyBeanMethods = false)
public class ProblemDetailsConfig {

    @Bean
    ProblemDetailsWriter problemDetailsWriter(JsonMapper jsonMapper) {
        return new ProblemDetailsWriter(jsonMapper);
    }

    @Bean
    ProblemDetailsWebFilter problemDetailsWebFilter(ProblemDetailsWriter writer) {
        return new ProblemDetailsWebFilter(writer);
    }

    /** /internal/** is never routed (design.md 7.2): 404 before security and routing. */
    @Bean
    InternalPathWebFilter internalPathWebFilter(ProblemDetailsWriter writer) {
        return new InternalPathWebFilter(writer);
    }

    /** Before Spring Boot's handler (order -1), which then backs off as it is a missing-bean default. */
    @Bean
    @Order(-2)
    ProblemDetailsErrorWebExceptionHandler problemDetailsErrorWebExceptionHandler(ProblemDetailsWriter writer) {
        return new ProblemDetailsErrorWebExceptionHandler(writer);
    }
}
