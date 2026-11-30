package com.cryptotrading.gateway.problem;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.json.ProblemDetailJacksonMixin;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class ProblemDetailsWebFilterTest {

    // Spring Boot's mapper has the same mixin (it flattens the ProblemDetail properties).
    final JsonMapper jsonMapper = JsonMapper.builder()
            .addMixIn(ProblemDetail.class, ProblemDetailJacksonMixin.class)
            .build();
    final ProblemDetailsWebFilter filter = new ProblemDetailsWebFilter(new ProblemDetailsWriter(jsonMapper));

    static WebFilterChain completingWith(HttpStatus status) {
        return exchange -> {
            exchange.getResponse().setStatusCode(status);
            return exchange.getResponse().setComplete();
        };
    }

    JsonNode body(MockServerWebExchange exchange) {
        return jsonMapper.readTree(exchange.getResponse().getBodyAsString().block());
    }

    @Test
    void emptyRateLimitResponseBecomesTooManyRequestsProblem() {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/me")
                .header("traceparent", "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"));

        StepVerifier.create(filter.filter(exchange, completingWith(HttpStatus.TOO_MANY_REQUESTS)))
                .verifyComplete();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(exchange.getResponse().getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        JsonNode body = body(exchange);
        assertThat(body.get("code").asString()).isEqualTo("TOO_MANY_REQUESTS");
        assertThat(body.get("status").asInt()).isEqualTo(429);
        assertThat(body.get("title").asString()).isEqualTo("Too many requests");
        assertThat(body.get("instance").asString()).isEqualTo("/api/me");
        assertThat(body.get("traceId").asString()).isEqualTo("4bf92f3577b34da6a3ce929d0e0e4736");
    }

    @Test
    void emptyUnauthorizedResponseBecomesUnauthorizedProblem() {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/me"));

        StepVerifier.create(filter.filter(exchange, completingWith(HttpStatus.UNAUTHORIZED)))
                .verifyComplete();

        JsonNode body = body(exchange);
        assertThat(body.get("code").asString()).isEqualTo("UNAUTHORIZED");
        assertThat(body.get("detail").asString()).isEqualTo("Authentication is required");
        assertThat(body.get("traceId").asString()).hasSize(32);
    }

    @Test
    void responsesWithABodyPassUnchanged() {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/me"));
        WebFilterChain proxied = ex -> {
            ex.getResponse().setStatusCode(HttpStatus.CONFLICT);
            return ex.getResponse()
                    .writeWith(Mono.just(ex.getResponse()
                            .bufferFactory()
                            .wrap("{\"code\":\"X\"}".getBytes(StandardCharsets.UTF_8))));
        };

        StepVerifier.create(filter.filter(exchange, proxied)).verifyComplete();

        assertThat(exchange.getResponse().getBodyAsString().block()).isEqualTo("{\"code\":\"X\"}");
    }

    @Test
    void successfulEmptyResponsesPassUnchanged() {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.options("/api/me"));

        StepVerifier.create(filter.filter(exchange, completingWith(HttpStatus.OK)))
                .verifyComplete();

        assertThat(exchange.getResponse().getBodyAsString().block()).isEmpty();
    }
}
