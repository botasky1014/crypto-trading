package com.cryptotrading.gateway.problem;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.json.ProblemDetailJacksonMixin;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ResponseStatusException;
import reactor.test.StepVerifier;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class ProblemDetailsErrorWebExceptionHandlerTest {

    // Spring Boot's mapper has the same mixin (it flattens the ProblemDetail properties).
    final JsonMapper jsonMapper = JsonMapper.builder()
            .addMixIn(ProblemDetail.class, ProblemDetailJacksonMixin.class)
            .build();
    final ProblemDetailsErrorWebExceptionHandler handler =
            new ProblemDetailsErrorWebExceptionHandler(new ProblemDetailsWriter(jsonMapper));

    JsonNode handle(Throwable error, MockServerWebExchange exchange) {
        StepVerifier.create(handler.handle(exchange, error)).verifyComplete();
        return jsonMapper.readTree(exchange.getResponse().getBodyAsString().block());
    }

    @Test
    void noRouteIsNotFoundProblem() {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/internal/x"));

        JsonNode body = handle(new ResponseStatusException(HttpStatus.NOT_FOUND), exchange);

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(body.get("code").asString()).isEqualTo("NOT_FOUND");
        assertThat(body.get("instance").asString()).isEqualTo("/internal/x");
    }

    @Test
    void missingServiceInstanceIsServiceUnavailable() {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/me"));

        JsonNode body = handle(
                new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Unable to find instance for account"),
                exchange);

        assertThat(body.get("code").asString()).isEqualTo("SERVICE_UNAVAILABLE");
        assertThat(body.get("status").asInt()).isEqualTo(503);
    }

    @Test
    void unexpectedErrorsHideTheirMessage() {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/me"));

        JsonNode body = handle(new IllegalStateException("secret internals"), exchange);

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(body.get("code").asString()).isEqualTo("INTERNAL_ERROR");
        assertThat(body.get("detail").asString()).isEqualTo("An unexpected error occurred");
        assertThat(body.toString()).doesNotContain("secret");
    }
}
