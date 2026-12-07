package com.cryptotrading.gateway.filter;

import com.cryptotrading.gateway.problem.ProblemDetailsWriter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/**
 * Service-to-service APIs are never reachable through the gateway (design.md 7.2): {@code /internal} and everything
 * under it get 404, before security and routing, so even a route added by mistake in Nacos cannot expose them
 * (P4-T04). The answer does not reveal whether such a path exists, with or without a token.
 */
public class InternalPathWebFilter implements WebFilter, Ordered {

    static final String PREFIX = "/internal";

    private final ProblemDetailsWriter writer;

    public InternalPathWebFilter(ProblemDetailsWriter writer) {
        this.writer = writer;
    }

    /** Right after the Problem Details filter, before Spring Security's filter chain (order -100). */
    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 1;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String path = exchange.getRequest().getPath().pathWithinApplication().value();
        if (isInternal(path)) {
            return writer.write(exchange.getRequest(), exchange.getResponse(), HttpStatus.NOT_FOUND);
        }
        return chain.filter(exchange);
    }

    /** {@code /internal}, {@code /internal/...}, also with doubled or trailing slashes; not {@code /internals}. */
    static boolean isInternal(String path) {
        String normalized = path.replaceAll("/{2,}", "/");
        return normalized.equals(PREFIX) || normalized.startsWith(PREFIX + "/");
    }
}
