package com.cryptotrading.gateway.problem;

import org.reactivestreams.Publisher;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.http.server.reactive.ServerHttpResponseDecorator;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/**
 * Adds a Problem Details body to every error response the gateway completes without a body: 401 /
 * 403 from Spring Security, 429 from the {@code RequestRateLimiter} filter, a rejected CORS
 * request, and so on. These components only set the status and call {@code setComplete()}.
 *
 * <p>Runs first, in front of Spring Security, so its response decorator sees all of them.
 * Responses proxied from a service are written with {@code writeWith} and pass unchanged.
 */
public class ProblemDetailsWebFilter implements WebFilter, Ordered {

    private final ProblemDetailsWriter writer;

    public ProblemDetailsWebFilter(ProblemDetailsWriter writer) {
        this.writer = writer;
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        if (HttpMethod.HEAD.equals(request.getMethod())) {
            return chain.filter(exchange);
        }
        return chain.filter(exchange.mutate()
                .response(new ProblemOnEmptyError(request, exchange.getResponse()))
                .build());
    }

    private final class ProblemOnEmptyError extends ServerHttpResponseDecorator {

        private final ServerHttpRequest request;
        private boolean bodyWritten;

        ProblemOnEmptyError(ServerHttpRequest request, ServerHttpResponse delegate) {
            super(delegate);
            this.request = request;
        }

        @Override
        public Mono<Void> writeWith(Publisher<? extends DataBuffer> body) {
            bodyWritten = true;
            return super.writeWith(body);
        }

        @Override
        public Mono<Void> writeAndFlushWith(Publisher<? extends Publisher<? extends DataBuffer>> body) {
            bodyWritten = true;
            return super.writeAndFlushWith(body);
        }

        @Override
        public Mono<Void> setComplete() {
            HttpStatusCode status = getStatusCode();
            if (!bodyWritten && !isCommitted() && status != null && status.isError()) {
                bodyWritten = true;
                return writer.write(request, getDelegate(), status);
            }
            return super.setComplete();
        }
    }
}
