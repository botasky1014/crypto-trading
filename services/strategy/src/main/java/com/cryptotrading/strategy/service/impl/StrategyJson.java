package com.cryptotrading.strategy.service.impl;

import java.util.Map;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** JSON of parameters and schemas: stored as text, returned as objects. */
final class StrategyJson {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final TypeReference<Map<String, Object>> OBJECT = new TypeReference<>() {};

    private StrategyJson() {}

    static JsonNode tree(Object value) {
        return JSON.valueToTree(value);
    }

    static JsonNode parse(String json) {
        return JSON.readTree(json);
    }

    static String write(JsonNode node) {
        return JSON.writeValueAsString(node);
    }

    static Map<String, Object> object(String json) {
        return JSON.readValue(json, OBJECT);
    }

    static Map<String, Object> object(JsonNode node) {
        return JSON.convertValue(node, OBJECT);
    }
}
