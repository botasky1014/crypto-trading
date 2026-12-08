package com.cryptotrading.common.audit;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.StreamWriteFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.MapperConfig;
import tools.jackson.databind.introspect.AnnotatedMember;
import tools.jackson.databind.introspect.JacksonAnnotationIntrospector;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Snapshots as JSON with secrets left out (design.md 5.9.2): properties marked {@link AuditMasked}, and properties
 * or map keys whose names look like secrets ({@link #SECRET_NAME}), at any depth. Built from the service's {@link
 * JsonMapper}, so values look as in its API (common-web writes amounts as strings); numbers never use an exponent.
 */
final class AuditJson {

    /** Names that are never recorded (case-insensitive substring). */
    static final Pattern SECRET_NAME = Pattern.compile(
            "(?i).*(password|passwd|secret|token|credential|cipher|private.?key|api.?key|key.?id|authorization).*");

    private final JsonMapper mapper;

    AuditJson(JsonMapper base) {
        this.mapper = base.rebuild()
                .annotationIntrospector(new MaskingIntrospector())
                .enable(StreamWriteFeature.WRITE_BIGDECIMAL_AS_PLAIN)
                .build();
    }

    /** The snapshot as JSON, or null for none. */
    @Nullable
    String write(@Nullable Object snapshot) {
        if (snapshot == null) {
            return null;
        }
        JsonNode tree = mapper.valueToTree(snapshot);
        strip(tree);
        return mapper.writeValueAsString(tree);
    }

    private static void strip(JsonNode node) {
        if (node instanceof ObjectNode object) {
            List<String> secrets = new ArrayList<>();
            for (String name : object.propertyNames()) {
                if (SECRET_NAME.matcher(name).matches()) {
                    secrets.add(name);
                }
            }
            object.remove(secrets);
        }
        for (JsonNode child : node) {
            strip(child);
        }
    }

    /** Ignores {@link AuditMasked} properties, only in this mapper. */
    private static final class MaskingIntrospector extends JacksonAnnotationIntrospector {

        private static final long serialVersionUID = 1L;

        @Override
        public boolean hasIgnoreMarker(MapperConfig<?> config, AnnotatedMember member) {
            return member.hasAnnotation(AuditMasked.class) || super.hasIgnoreMarker(config, member);
        }
    }
}
