package com.cryptotrading.common.web.openapi;

import io.swagger.v3.core.converter.AnnotatedType;
import io.swagger.v3.core.converter.ModelConverter;
import io.swagger.v3.core.converter.ModelConverterContext;
import io.swagger.v3.core.util.Json;
import io.swagger.v3.oas.models.media.JsonSchema;
import io.swagger.v3.oas.models.media.Schema;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Makes the OpenAPI schemas of this project's DTOs follow the same nullness rules as the code
 * (NullAway, JSpecify): every property is non-null and always present unless it is annotated with
 * {@code @Nullable}. Without this, springdoc marks every property optional and none nullable, and
 * the TypeScript types generated from the documents (P1-T06) would be {@code userId?: string}.
 *
 * <p>For classes in {@code com.cryptotrading} (enums excluded):
 *
 * <ul>
 *   <li>every property is listed in {@code required} (Jackson writes {@code null} values, so the
 *       key is always there);
 *   <li>a property whose field carries {@code @Nullable} also allows {@code null}: {@code "null"} is
 *       added to its {@code type} (and to its {@code enum}, if any); a {@code $ref} becomes {@code
 *       oneOf: [$ref, {type: null}]}.
 * </ul>
 *
 * <p>Requests follow the same rule: generated clients send every property, {@code null} where
 * allowed.
 */
public class NullabilityModelConverter implements ModelConverter {

    static final String PACKAGE_PREFIX = "com.cryptotrading.";
    static final String NULL_TYPE = "null";
    private static final String REF_PREFIX = "#/components/schemas/";

    @Override
    public @Nullable Schema resolve(AnnotatedType type, ModelConverterContext context, Iterator<ModelConverter> chain) {
        if (!chain.hasNext()) {
            return null;
        }
        Schema resolved = chain.next().resolve(type, context, chain);
        if (resolved == null || type.getType() == null) {
            return resolved;
        }
        Class<?> raw = Json.mapper().constructType(type.getType()).getRawClass();
        if (raw.isEnum() || !raw.getName().startsWith(PACKAGE_PREFIX)) {
            return resolved;
        }
        Schema model = resolved;
        String ref = resolved.get$ref();
        if (ref != null) {
            model = context.getDefinedModels().get(ref.substring(ref.lastIndexOf('/') + 1));
        }
        if (model != null) {
            applyNullness(model, raw);
        }
        return resolved;
    }

    @SuppressWarnings({"rawtypes", "unchecked"}) // swagger's Schema API is raw-typed
    static void applyNullness(Schema model, Class<?> type) {
        Map<String, Schema> properties = model.getProperties();
        if (properties == null) {
            return;
        }
        Set<String> required = new LinkedHashSet<>(model.getRequired() == null ? List.of() : model.getRequired());
        for (Map.Entry<String, Schema> property : properties.entrySet()) {
            required.add(property.getKey());
            Field field = findField(type, property.getKey());
            if (field != null && isNullable(field)) {
                property.setValue(nullable(property.getValue()));
            }
        }
        model.setRequired(new ArrayList<>(required));
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    static Schema nullable(Schema property) {
        String ref = property.get$ref();
        if (ref != null) {
            Schema reference = new JsonSchema().$ref(ref.startsWith("#") ? ref : REF_PREFIX + ref);
            return new JsonSchema().oneOf(List.of(reference, new JsonSchema().typesItem(NULL_TYPE)));
        }
        Set<String> types =
                property.getTypes() == null ? new LinkedHashSet<>() : new LinkedHashSet<>(property.getTypes());
        if (types.isEmpty() && property.getType() != null) {
            types.add(property.getType());
        }
        if (!types.isEmpty()) {
            types.add(NULL_TYPE);
            property.setTypes(types);
        }
        List values = property.getEnum();
        if (values != null && !values.contains(null)) {
            List withNull = new ArrayList(values);
            withNull.add(null);
            property.setEnum(withNull);
        }
        return property;
    }

    private static boolean isNullable(Field field) {
        // JSpecify @Nullable is a type-use annotation: it sits on the field's type, not the field.
        return field.getAnnotatedType().isAnnotationPresent(Nullable.class)
                || field.isAnnotationPresent(Nullable.class);
    }

    private static @Nullable Field findField(Class<?> type, String name) {
        for (Class<?> current = type; current != null && current != Object.class; current = current.getSuperclass()) {
            try {
                return current.getDeclaredField(name);
            } catch (NoSuchFieldException e) {
                // try the superclass
            }
        }
        return null;
    }
}
