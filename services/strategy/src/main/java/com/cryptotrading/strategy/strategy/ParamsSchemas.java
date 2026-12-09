package com.cryptotrading.strategy.strategy;

import com.cryptotrading.strategy.model.dto.ParamViolation;
import com.networknt.schema.Error;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import com.networknt.schema.path.NodePath;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * Checks parameters against the JSON Schema (draft 2020-12) of their strategy type. Schemas are compiled once per
 * text (they only change with a migration).
 */
@Component
public class ParamsSchemas {

    /** The violation of a value not being an object at all. */
    static final String PARAMS = "params";

    private final SchemaRegistry registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12);
    private final Map<String, Schema> compiled = new ConcurrentHashMap<>();

    /** The violations of {@code params}, one per field and rule, in the validator's order; empty when valid. */
    public List<ParamViolation> check(String schemaJson, JsonNode params) {
        Schema schema = compiled.computeIfAbsent(schemaJson, registry::getSchema);
        LinkedHashSet<ParamViolation> violations = new LinkedHashSet<>();
        for (Error error : schema.validate(params)) {
            violations.add(new ParamViolation(field(error), error.getKeyword()));
        }
        return List.copyOf(violations);
    }

    /** The parameter an error is about: the missing or extra property, else the first step of the instance path. */
    private static String field(Error error) {
        String property = error.getProperty();
        if (property != null && !property.isEmpty()) {
            return property;
        }
        NodePath location = error.getInstanceLocation();
        if (location.getNameCount() > 0) {
            return location.getName(0);
        }
        return PARAMS;
    }
}
