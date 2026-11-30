package com.cryptotrading.common.web.openapi;

import static org.assertj.core.api.Assertions.assertThat;

import io.swagger.v3.core.converter.AnnotatedType;
import io.swagger.v3.core.converter.ModelConverters;
import io.swagger.v3.oas.models.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

class NullabilityModelConverterTest {

    enum Color {
        RED,
        GREEN
    }

    record Inner(String value) {}

    record Sample(
            String id,
            @Nullable String email,
            Color color,
            @Nullable Color favorite,
            Instant createdAt,
            Inner inner,
            @Nullable Inner optionalInner,
            List<String> tags) {}

    static Map<String, Schema> read(Class<?> type) {
        ModelConverters converters = new ModelConverters(true);
        converters.addConverter(new NullabilityModelConverter());
        return converters.readAll(new AnnotatedType(type));
    }

    @Test
    void everyPropertyIsRequired() {
        Schema sample = read(Sample.class).get("Sample");

        assertThat(sample.getRequired())
                .containsExactlyInAnyOrder(
                        "id", "email", "color", "favorite", "createdAt", "inner", "optionalInner", "tags");
        assertThat(read(Sample.class).get("Inner").getRequired()).containsExactly("value");
    }

    @Test
    void nonNullPropertiesStayNonNull() {
        Map<String, Schema> properties = read(Sample.class).get("Sample").getProperties();

        assertThat(properties.get("id").getTypes()).containsExactly("string");
        assertThat(properties.get("color").getEnum()).containsExactly("RED", "GREEN");
        assertThat(properties.get("inner").get$ref()).isEqualTo("#/components/schemas/Inner");
    }

    @Test
    void nullablePropertiesAllowNull() {
        Map<String, Schema> properties = read(Sample.class).get("Sample").getProperties();

        assertThat(properties.get("email").getTypes()).containsExactlyInAnyOrder("string", "null");
        assertThat(properties.get("favorite").getTypes()).containsExactlyInAnyOrder("string", "null");
        assertThat(properties.get("favorite").getEnum()).containsExactly("RED", "GREEN", null);
    }

    @Test
    void nullableReferencesBecomeOneOfWithNull() {
        Map<String, Schema> properties = read(Sample.class).get("Sample").getProperties();
        Schema optionalInner = properties.get("optionalInner");

        assertThat(optionalInner.get$ref()).isNull();
        @SuppressWarnings("unchecked")
        List<Schema> oneOf = optionalInner.getOneOf();
        assertThat(oneOf).hasSize(2);
        assertThat(oneOf.get(0).get$ref()).isEqualTo("#/components/schemas/Inner");
        assertThat(oneOf.get(1).getTypes()).containsExactly("null");
    }

    @Test
    void classesOutsideTheProjectAreLeftAlone() {
        Map<String, Schema> models = read(java.awt.Point.class);

        models.values().forEach(model -> assertThat(model.getRequired()).isNull());
    }
}
