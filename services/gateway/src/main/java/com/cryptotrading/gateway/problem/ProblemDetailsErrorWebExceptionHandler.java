package com.cryptotrading.gateway.problem;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.webflux.error.ErrorWebExceptionHandler;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * Exceptions as Problem Details instead of Spring Boot's default error JSON: no route (404), no
 * instance of the target service (503), service not reachable (502 / 504), anything else (500,
 * generic detail, stack trace only in the log).
 */
public class ProblemDetailsErrorWebExceptionHandler implements ErrorWebExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ProblemDetailsErrorWebExceptionHandler.class);

    private final ProblemDetailsWriter writer;

    public ProblemDetailsErrorWebExceptionHandler(ProblemDetailsWriter writer) {
        this.writer = writer;
    }

    @Override
    public Mono<Void> handle(ServerWebExchange exchange, Throwable ex) {
        if (exchange.getResponse().isCommitted()) {
            return Mono.error(ex);
        }
        HttpStatusCode status =
                ex instanceof ResponseStatusException rse ? rse.getStatusCode() : HttpStatus.INTERNAL_SERVER_ERROR;
        String traceId = TraceIds.resolve(exchange.getRequest());
        String detail = ProblemDetailsWriter.defaultDetail(status);
        if (status.value() == HttpStatus.INTERNAL_SERVER_ERROR.value()) {
            detail = "An unexpected error occurred";
            log.error("Unhandled exception [traceId={}]", traceId, ex);
        } else if (status.is5xxServerError()) {
            log.warn("Request failed with {} [traceId={}]: {}", status.value(), traceId, ex.getMessage());
        } else {
            log.debug("Request failed with {}: {}", status.value(), ex.getMessage());
        }
        exchange.getResponse().getHeaders().clearContentHeaders();
        return writer.write(exchange.getRequest(), exchange.getResponse(), status, detail, traceId);
    }
}
