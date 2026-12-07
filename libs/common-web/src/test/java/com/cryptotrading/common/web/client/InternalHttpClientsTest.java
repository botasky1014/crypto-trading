package com.cryptotrading.common.web.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.support.HttpRequestWrapper;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.util.UriComponentsBuilder;

/** Token handling of the internal clients against a stand-in Keycloak token endpoint and a stand-in service. */
class InternalHttpClientsTest {

    interface PingApi {

        @GetExchange("/internal/ping")
        String ping();
    }

    HttpServer server;
    final AtomicInteger tokenRequests = new AtomicInteger();
    final List<String> tokenRequestBodies = new CopyOnWriteArrayList<>();
    final List<String> tokenRequestAuthorizations = new CopyOnWriteArrayList<>();
    final List<String> pingAuthorizations = new CopyOnWriteArrayList<>();
    volatile int expiresIn = 300;
    volatile int rejectNextPings;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/realms/crypto-trading/protocol/openid-connect/token", exchange -> {
            int n = tokenRequests.incrementAndGet();
            tokenRequestBodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            tokenRequestAuthorizations.add(exchange.getRequestHeaders().getFirst("Authorization"));
            respond(
                    exchange,
                    200,
                    "{\"access_token\":\"token-" + n + "\",\"token_type\":\"Bearer\",\"expires_in\":" + expiresIn
                            + "}");
        });
        server.createContext("/internal/ping", exchange -> {
            pingAuthorizations.add(exchange.getRequestHeaders().getFirst("Authorization"));
            if (rejectNextPings > 0) {
                rejectNextPings--;
                respond(exchange, 401, "{}");
            } else {
                respond(exchange, 200, "pong");
            }
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders()
                .add("Content-Type", status == 200 && body.startsWith("{") ? "application/json" : "text/plain");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private URI base() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }

    private InternalHttpClients clients(Map<String, URI> urls, ClientHttpRequestInterceptor loadBalancer) {
        return new InternalHttpClients(
                "svc-account",
                "s3cret",
                base() + "/realms/crypto-trading/protocol/openid-connect/token",
                Duration.ofSeconds(2),
                Duration.ofSeconds(5),
                urls,
                loadBalancer);
    }

    private PingApi ledger() {
        return clients(Map.of("ledger", base()), null).create(PingApi.class, "ledger");
    }

    @Test
    void tokenIsFetchedOnceWithTheClientCredentialsAndReused() {
        PingApi ledger = ledger();

        assertThat(ledger.ping()).isEqualTo("pong");
        assertThat(ledger.ping()).isEqualTo("pong");
        assertThat(ledger.ping()).isEqualTo("pong");

        assertThat(tokenRequests).hasValue(1);
        assertThat(pingAuthorizations).containsOnly("Bearer token-1");
        assertThat(tokenRequestBodies.getFirst()).contains("grant_type=client_credentials");
        assertThat(tokenRequestAuthorizations.getFirst())
                .isEqualTo("Basic "
                        + Base64.getEncoder().encodeToString("svc-account:s3cret".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void clientsOfOneServiceShareTheToken() {
        InternalHttpClients clients = clients(Map.of("ledger", base(), "order", base()), null);

        clients.create(PingApi.class, "ledger").ping();
        clients.create(PingApi.class, "order").ping();

        assertThat(tokenRequests).hasValue(1);
    }

    @Test
    void tokenAboutToExpireIsFetchedAgain() {
        // Within the 60 s clock skew: treated as expired.
        expiresIn = 30;
        PingApi ledger = ledger();

        ledger.ping();
        ledger.ping();

        assertThat(tokenRequests).hasValue(2);
        assertThat(pingAuthorizations).containsExactly("Bearer token-1", "Bearer token-2");
    }

    @Test
    void rejectedTokenIsDroppedAndTheNextCallGetsANewOne() {
        rejectNextPings = 1;
        PingApi ledger = ledger();

        assertThatThrownBy(ledger::ping).isInstanceOf(HttpClientErrorException.Unauthorized.class);
        assertThat(ledger.ping()).isEqualTo("pong");

        assertThat(pingAuthorizations).containsExactly("Bearer token-1", "Bearer token-2");
    }

    @Test
    void serviceWithoutFixedUrlGoesThroughTheLoadBalancer() {
        // Stand-in for Spring Cloud's interceptor: resolves http://ledger to the test server.
        ClientHttpRequestInterceptor loadBalancer = (request, body, execution) -> {
            assertThat(request.getURI().getHost()).isEqualTo("ledger");
            HttpRequest resolved = new HttpRequestWrapper(request) {
                @Override
                public URI getURI() {
                    return UriComponentsBuilder.fromUri(request.getURI())
                            .host("127.0.0.1")
                            .port(server.getAddress().getPort())
                            .build()
                            .toUri();
                }
            };
            return execution.execute(resolved, body);
        };

        assertThat(clients(Map.of(), loadBalancer)
                        .create(PingApi.class, "ledger")
                        .ping())
                .isEqualTo("pong");
        assertThat(pingAuthorizations).containsExactly("Bearer token-1");
    }

    @Test
    void serviceWithoutUrlOrLoadBalancerIsAnError() {
        assertThatThrownBy(() -> clients(Map.of(), null).create(PingApi.class, "ledger"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("crypto-trading.internal-client.urls.ledger");
    }

    @Test
    void autoConfigurationNeedsTheSecretAndDefaultsTheClientId() {
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(InternalClientAutoConfiguration.class))
                .withPropertyValues(
                        "spring.application.name=account",
                        "spring.security.oauth2.resourceserver.jwt.issuer-uri=" + base() + "/realms/crypto-trading",
                        "crypto-trading.internal-client.urls.ledger=" + base());

        runner.run(context -> assertThat(context).doesNotHaveBean(InternalHttpClients.class));
        runner.withPropertyValues("crypto-trading.internal-client.client-secret=s3cret")
                .run(context -> {
                    assertThat(context.getBean(InternalHttpClients.class)
                                    .create(PingApi.class, "ledger")
                                    .ping())
                            .isEqualTo("pong");
                    assertThat(tokenRequestAuthorizations.getFirst())
                            .isEqualTo("Basic "
                                    + Base64.getEncoder()
                                            .encodeToString("svc-account:s3cret".getBytes(StandardCharsets.UTF_8)));
                });
    }
}
