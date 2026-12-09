package com.cryptotrading.account.client;

import com.cryptotrading.account.config.ConfigAdminProperties;
import com.cryptotrading.account.model.dto.NacosConfig;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;

/**
 * Nacos 3 admin config API ({@code /v3/admin/cs/config}) as account {@code config-admin} (design.md 5.10, P6-T05).
 * Nacos 3 has no v1 / v2 OpenAPI any more (P0-T06). The access token of {@code /v3/auth/user/login} is cached until
 * shortly before it expires. A compare-and-set write sends the expected md5 as header {@code casMd5}: Nacos refuses
 * it with code 20005 when the stored md5 differs (a {@code casMd5} form field is ignored, tested 2026-12-09).
 */
@Component
public class NacosConfigClient {

    /** Nacos result code of a config that does not exist. */
    static final int NOT_FOUND = 20004;

    /** Nacos result code of a compare-and-set write that found another md5. */
    static final int CAS_CONFLICT = 20005;

    /** A token is renewed this long before Nacos says it expires. */
    private static final Duration TOKEN_MARGIN = Duration.ofMinutes(1);

    private final ConfigAdminProperties properties;
    private final RestClient rest;
    private final Clock clock;

    private @Nullable String token;
    private Instant tokenExpiresAt = Instant.MIN;

    public NacosConfigClient(ConfigAdminProperties properties, ObjectProvider<Clock> clock) {
        this.properties = properties;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(properties.getTimeout()).build());
        factory.setReadTimeout(properties.getTimeout());
        this.rest = RestClient.builder()
                .requestFactory(factory)
                .baseUrl("http://" + properties.getServerAddr() + properties.getContextPath())
                // Nacos answers errors with a JSON body and a result code; read them instead of throwing.
                .defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {})
                .build();
    }

    /**
     * The config, or empty when it does not exist.
     *
     * @throws NacosException when Nacos cannot be reached or refuses the request
     */
    public Optional<NacosConfig> get(String dataId) {
        JsonNode body = call(() -> rest.get()
                .uri(uri -> uri.path("/v3/admin/cs/config")
                        .queryParam("dataId", dataId)
                        .queryParam("groupName", properties.getGroup())
                        .queryParam("namespaceId", properties.getNamespace())
                        .queryParam("accessToken", token())
                        .build())
                .retrieve()
                .body(JsonNode.class));
        int code = code(body);
        if (code == NOT_FOUND) {
            return Optional.empty();
        }
        if (code != 0) {
            forgetToken();
            throw new NacosException("Reading " + dataId + " failed: " + body);
        }
        JsonNode data = body.path("data");
        String modifyTime = data.path("modifyTime").asString("");
        return Optional.of(new NacosConfig(
                dataId,
                data.path("content").asString(""),
                data.path("md5").asString(""),
                modifyTime.isEmpty() ? null : Instant.ofEpochMilli(Long.parseLong(modifyTime))));
    }

    /**
     * Writes the config (type yaml).
     *
     * @param casMd5 the md5 the stored config must have, or null to write unconditionally (a new config)
     * @throws NacosConflictException when {@code casMd5} no longer matches
     * @throws NacosException when Nacos cannot be reached or refuses the request
     */
    public void publish(String dataId, String content, @Nullable String casMd5) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("dataId", dataId);
        form.add("groupName", properties.getGroup());
        form.add("namespaceId", properties.getNamespace());
        form.add("content", content);
        form.add("type", "yaml");
        JsonNode body = call(() -> rest.post()
                .uri(uri -> uri.path("/v3/admin/cs/config")
                        .queryParam("accessToken", token())
                        .build())
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .headers(headers -> {
                    if (casMd5 != null) {
                        headers.set("casMd5", casMd5);
                    }
                })
                .body(form)
                .retrieve()
                .body(JsonNode.class));
        int code = code(body);
        if (code == CAS_CONFLICT) {
            throw new NacosConflictException("Config " + dataId + " changed: " + body);
        }
        if (code != 0 || !body.path("data").asBoolean(false)) {
            forgetToken();
            throw new NacosException("Writing " + dataId + " failed: " + body);
        }
    }

    private synchronized String token() {
        Instant now = clock.instant();
        String current = token;
        if (current != null && now.isBefore(tokenExpiresAt)) {
            return current;
        }
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("username", properties.getUsername());
        form.add("password", properties.getPassword());
        JsonNode body = call(() -> rest.post()
                .uri("/v3/auth/user/login")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form)
                .retrieve()
                .body(JsonNode.class));
        String accessToken = body.path("accessToken").asString("");
        if (accessToken.isEmpty()) {
            // The body of a failed login carries no secret, only the reason.
            throw new NacosException("Nacos login of " + properties.getUsername() + " failed: " + body);
        }
        long ttlSeconds = body.path("tokenTtl").asLong(0);
        token = accessToken;
        tokenExpiresAt = now.plusSeconds(ttlSeconds).minus(TOKEN_MARGIN);
        return accessToken;
    }

    /** After a refusal the token may be the cause (e.g. Nacos restarted with another key): log in again next time. */
    private synchronized void forgetToken() {
        token = null;
    }

    private static int code(JsonNode body) {
        return body.path("code").asInt(-1);
    }

    private static JsonNode call(Call call) {
        try {
            JsonNode body = call.run();
            if (body == null) {
                throw new NacosException("Empty response from Nacos");
            }
            return body;
        } catch (RestClientException e) {
            throw new NacosException("Nacos not reachable: " + e.getMessage(), e);
        }
    }

    @FunctionalInterface
    private interface Call {
        @Nullable
        JsonNode run();
    }

    /** Nacos could not be reached, refused the request or answered with an error code. */
    public static class NacosException extends RuntimeException {

        private static final long serialVersionUID = 1L;

        NacosException(String message) {
            super(message);
        }

        NacosException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** A compare-and-set write found another md5: the config changed meanwhile. */
    public static class NacosConflictException extends NacosException {

        private static final long serialVersionUID = 1L;

        NacosConflictException(String message) {
            super(message);
        }
    }
}
