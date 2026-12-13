package com.cryptotrading.common.web.client;

import io.micrometer.observation.ObservationRegistry;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;
import javax.net.ssl.SSLContext;
import org.jspecify.annotations.Nullable;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.oauth2.client.AuthorizedClientServiceOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.InMemoryOAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientProviderBuilder;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.client.OAuth2ClientHttpRequestInterceptor;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.support.RestClientAdapter;
import org.springframework.web.service.invoker.HttpServiceProxyFactory;

/**
 * Creates HTTP Interface clients for other services' {@code /internal/**} (design.md 3.4, 7.2; P4-T04). Every request
 * carries a client_credentials access token of this service's Keycloak client. The token is fetched on the first
 * call, kept for all calls of all clients, and fetched again shortly before it expires (Spring Security's default
 * clock skew, 60 s) or after the other service answered 401 / 403 for it.
 *
 * <pre>{@code
 * LedgerInternalApi ledger = internalHttpClients.create(LedgerInternalApi.class, "ledger");
 * }</pre>
 */
public class InternalHttpClients {

    static final String REGISTRATION_ID = "internal";

    private final RestClient.Builder builder;
    private final @Nullable ClientHttpRequestInterceptor loadBalancer;
    private final Map<String, URI> urls;

    /** Without observations (no client spans, no trace headers); used by tests. */
    public InternalHttpClients(
            String clientId,
            String clientSecret,
            String tokenUri,
            Duration connectTimeout,
            Duration readTimeout,
            Map<String, URI> urls,
            @Nullable ClientHttpRequestInterceptor loadBalancer) {
        this(
                clientId,
                clientSecret,
                tokenUri,
                connectTimeout,
                readTimeout,
                urls,
                loadBalancer,
                ObservationRegistry.NOOP);
    }

    /**
     * @param loadBalancer resolves {@code http://<service id>} through service discovery; {@code null} when the
     *     service has no load balancer (then every target needs a fixed URL)
     * @param observationRegistry records a client observation per call, which also puts the trace context
     *     ({@code traceparent}) on the request (P8-T02)
     */
    public InternalHttpClients(
            String clientId,
            String clientSecret,
            String tokenUri,
            Duration connectTimeout,
            Duration readTimeout,
            Map<String, URI> urls,
            @Nullable ClientHttpRequestInterceptor loadBalancer,
            ObservationRegistry observationRegistry) {
        this(
                clientId,
                clientSecret,
                tokenUri,
                connectTimeout,
                readTimeout,
                urls,
                loadBalancer,
                observationRegistry,
                null);
    }

    /**
     * @param sslContext this service's certificate for service-to-service mTLS (P9-T11, {@code
     *     com.cryptotrading.common.web.tls.InternalTls}); {@code null} without mTLS. Instances registered as secure
     *     in service discovery are then called over HTTPS (the load balancer picks the scheme).
     */
    public InternalHttpClients(
            String clientId,
            String clientSecret,
            String tokenUri,
            Duration connectTimeout,
            Duration readTimeout,
            Map<String, URI> urls,
            @Nullable ClientHttpRequestInterceptor loadBalancer,
            ObservationRegistry observationRegistry,
            @Nullable SSLContext sslContext) {
        ClientRegistration registration = ClientRegistration.withRegistrationId(REGISTRATION_ID)
                .clientId(clientId)
                .clientSecret(clientSecret)
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
                .tokenUri(tokenUri)
                .build();
        InMemoryClientRegistrationRepository registrations = new InMemoryClientRegistrationRepository(registration);
        InMemoryOAuth2AuthorizedClientService tokens = new InMemoryOAuth2AuthorizedClientService(registrations);
        AuthorizedClientServiceOAuth2AuthorizedClientManager manager =
                new AuthorizedClientServiceOAuth2AuthorizedClientManager(registrations, tokens);
        manager.setAuthorizedClientProvider(OAuth2AuthorizedClientProviderBuilder.builder()
                .clientCredentials()
                .build());

        OAuth2ClientHttpRequestInterceptor oauth2 = new OAuth2ClientHttpRequestInterceptor(manager);
        oauth2.setClientRegistrationIdResolver(request -> REGISTRATION_ID);
        // One token for the whole service, whoever's request triggered the call.
        Authentication service = new AnonymousAuthenticationToken(
                clientId, clientId, AuthorityUtils.createAuthorityList("ROLE_SERVICE"));
        oauth2.setPrincipalResolver(request -> service);
        oauth2.setAuthorizationFailureHandler(OAuth2ClientHttpRequestInterceptor.authorizationFailureHandler(tokens));

        HttpClient.Builder http = HttpClient.newBuilder().connectTimeout(connectTimeout);
        if (sslContext != null) {
            http.sslContext(sslContext);
        }
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(http.build());
        requestFactory.setReadTimeout(readTimeout);
        this.builder = RestClient.builder()
                .requestFactory(requestFactory)
                .requestInterceptor(oauth2)
                .observationRegistry(observationRegistry);
        this.loadBalancer = loadBalancer;
        this.urls = Map.copyOf(urls);
    }

    /**
     * An HTTP Interface client of {@code serviceId} ({@code spring.application.name} of the target).
     *
     * @throws IllegalStateException when the service is neither in {@code crypto-trading.internal-client.urls} nor
     *     reachable through a load balancer
     */
    public <T> T create(Class<T> api, String serviceId) {
        RestClient.Builder client = builder.clone();
        URI fixed = urls.get(serviceId);
        if (fixed != null) {
            client.baseUrl(fixed.toString());
        } else if (loadBalancer != null) {
            client.baseUrl("http://" + serviceId).requestInterceptor(loadBalancer);
        } else {
            throw new IllegalStateException(
                    "No URL for service " + serviceId + ": add spring-cloud-starter-loadbalancer" + " or set "
                            + InternalClientProperties.PREFIX + ".urls." + serviceId);
        }
        return HttpServiceProxyFactory.builderFor(RestClientAdapter.create(client.build()))
                .build()
                .createClient(api);
    }
}
