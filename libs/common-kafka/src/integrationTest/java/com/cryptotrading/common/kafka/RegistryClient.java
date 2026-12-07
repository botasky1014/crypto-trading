package com.cryptotrading.common.kafka;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The Apicurio REST calls of scripts/schema-register.sh, for tests: create or find the artifact
 * {@code <topic>-value} in group {@code default}, and set its BACKWARD compatibility rule. Public for the outbox
 * test in another package.
 */
public record RegistryClient(String registryUrl) {

    public static final JsonMapper JSON = JsonMapper.builder().build();
    static final HttpClient HTTP = HttpClient.newHttpClient();

    /** Response status and body. */
    public record Response(int status, String body) {}

    public Response register(String topic, String schema, boolean dryRun) {
        ObjectNode body = JSON.createObjectNode();
        body.put("artifactId", topic + "-value");
        body.put("artifactType", "AVRO");
        ObjectNode content = body.putObject("firstVersion").putObject("content");
        content.put("content", schema);
        content.put("contentType", "application/json");
        return post(
                "/groups/default/artifacts?ifExists=FIND_OR_CREATE_VERSION&canonical=true&dryRun=" + dryRun,
                body.toString());
    }

    public Response backwardRule(String topic) {
        return post(
                "/groups/default/artifacts/" + topic + "-value/rules",
                "{\"ruleType\":\"COMPATIBILITY\",\"config\":\"BACKWARD\"}");
    }

    /** Schema by id through the Confluent-compatible API (what Kafka UI uses to decode messages). */
    Response confluentSchema(int id) {
        return get(registryUrl.replace("/apis/registry/v3", "/apis/ccompat/v7") + "/schemas/ids/" + id);
    }

    private Response post(String path, String json) {
        return send(HttpRequest.newBuilder(URI.create(registryUrl + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json))
                .build());
    }

    private Response get(String url) {
        return send(HttpRequest.newBuilder(URI.create(url)).GET().build());
    }

    private static Response send(HttpRequest request) {
        try {
            HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
            return new Response(response.statusCode(), response.body());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
