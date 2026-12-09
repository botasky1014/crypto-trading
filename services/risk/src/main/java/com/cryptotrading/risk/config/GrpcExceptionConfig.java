package com.cryptotrading.risk.config;

import com.cryptotrading.risk.service.PortfolioUnavailableException;
import io.grpc.Status;
import io.grpc.StatusException;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessException;
import org.springframework.grpc.server.exception.GrpcExceptionHandler;

/**
 * Redis or (for R06 / R07) ledger's portfolio summary not reachable: the rules cannot be judged, so the call fails with {@code UNAVAILABLE} (the caller may retry)
 * instead of passing an unchecked order. Other exceptions keep Spring gRPC's default mapping.
 */
@Configuration(proxyBeanMethods = false)
public class GrpcExceptionConfig {

    private static final Logger log = LoggerFactory.getLogger(GrpcExceptionConfig.class);

    @Bean
    GrpcExceptionHandler dataAccessExceptionHandler() {
        return new GrpcExceptionHandler() {
            @Override
            public @Nullable StatusException handleException(Throwable exception) {
                if (exception instanceof PortfolioUnavailableException) {
                    return Status.UNAVAILABLE
                            .withDescription("Portfolio figures not available")
                            .asException();
                }
                if (exception instanceof DataAccessException) {
                    log.warn("Risk check failed, Redis not available: {}", exception.getMessage());
                    return Status.UNAVAILABLE
                            .withDescription("Market data or counters not available")
                            .asException();
                }
                return null;
            }
        };
    }
}
