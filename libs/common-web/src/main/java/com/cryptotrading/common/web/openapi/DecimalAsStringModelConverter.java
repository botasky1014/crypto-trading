package com.cryptotrading.common.web.openapi;

import io.swagger.v3.core.converter.AnnotatedType;
import io.swagger.v3.core.converter.ModelConverter;
import io.swagger.v3.core.converter.ModelConverterContext;
import io.swagger.v3.core.util.Json;
import io.swagger.v3.oas.models.media.JsonSchema;
import io.swagger.v3.oas.models.media.Schema;
import java.math.BigDecimal;
import java.util.Iterator;
import org.jspecify.annotations.Nullable;

/**
 * Describes {@link BigDecimal} as {@code {"type": "string", "format": "decimal"}}, which is how it is written
 * ({@link com.cryptotrading.common.web.jackson.JacksonConventions}: amounts are plain decimal strings, design.md 7.1).
 * springdoc would document it as {@code number}, and the generated TypeScript types would not match the JSON.
 */
public class DecimalAsStringModelConverter implements ModelConverter {

    static final String FORMAT = "decimal";

    @Override
    @SuppressWarnings("rawtypes") // swagger's Schema API is raw-typed
    public @Nullable Schema resolve(AnnotatedType type, ModelConverterContext context, Iterator<ModelConverter> chain) {
        if (type.getType() != null
                && Json.mapper().constructType(type.getType()).getRawClass() == BigDecimal.class) {
            JsonSchema schema = new JsonSchema();
            schema.addType("string");
            schema.setFormat(FORMAT);
            return schema;
        }
        return chain.hasNext() ? chain.next().resolve(type, context, chain) : null;
    }
}
