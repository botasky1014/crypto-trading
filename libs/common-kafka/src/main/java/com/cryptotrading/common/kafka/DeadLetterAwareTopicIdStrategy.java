package com.cryptotrading.common.kafka;

import io.apicurio.registry.resolver.ParsedSchema;
import io.apicurio.registry.resolver.data.Record;
import io.apicurio.registry.resolver.strategy.ArtifactReference;
import io.apicurio.registry.serde.strategy.TopicIdStrategy;

/**
 * Apicurio's topic naming ({@code <topic>-value}, design.md 6.2: one artifact per topic), except that a
 * dead letter topic uses the artifact of its source topic: {@code md.trades.DLT} → {@code md.trades-value}.
 * A record moved to the DLT keeps its schema, so nothing has to be registered for the DLT topics and
 * Kafka UI decodes them like the source topic.
 */
public class DeadLetterAwareTopicIdStrategy<T> extends TopicIdStrategy<T> {

    @Override
    public ArtifactReference artifactReference(Record<Object> data, ParsedSchema<T> parsedSchema) {
        ArtifactReference reference = super.artifactReference(data, parsedSchema);
        String artifactId = reference.getArtifactId();
        int suffix = artifactId.lastIndexOf(DeadLetterTopics.SUFFIX + "-");
        if (suffix < 0) {
            return reference;
        }
        String sourceArtifactId =
                artifactId.substring(0, suffix) + artifactId.substring(suffix + DeadLetterTopics.SUFFIX.length());
        return ArtifactReference.builder()
                .groupId(reference.getGroupId())
                .artifactId(sourceArtifactId)
                .build();
    }
}
