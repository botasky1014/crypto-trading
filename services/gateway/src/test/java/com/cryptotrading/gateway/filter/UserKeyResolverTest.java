package com.cryptotrading.gateway.filter;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.security.Principal;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

class UserKeyResolverTest {

    final UserKeyResolver resolver = new UserKeyResolver();

    static ServerWebExchange exchangeWith(Mono<Principal> principal) {
        ServerWebExchange exchange = mock(ServerWebExchange.class);
        when(exchange.getPrincipal()).thenReturn(principal);
        return exchange;
    }

    @Test
    void keyIsTheSubjectOfTheToken() {
        Jwt jwt = Jwt.withTokenValue("t")
                .header("alg", "none")
                .subject("8d3c5a4e-0b7f-4c1e-9a8b-2f6d1e0c3b4a")
                .claim("preferred_username", "alice")
                .issuedAt(Instant.now())
                .build();

        StepVerifier.create(resolver.resolve(exchangeWith(Mono.just(new JwtAuthenticationToken(jwt)))))
                .expectNext("8d3c5a4e-0b7f-4c1e-9a8b-2f6d1e0c3b4a")
                .verifyComplete();
    }

    @Test
    void noKeyWithoutToken() {
        StepVerifier.create(resolver.resolve(exchangeWith(Mono.empty()))).verifyComplete();
    }

    @Test
    void otherPrincipalsHaveNoKey() {
        Principal anonymous = () -> "anonymous";

        StepVerifier.create(resolver.resolve(exchangeWith(Mono.just(anonymous))))
                .verifyComplete();
    }
}
