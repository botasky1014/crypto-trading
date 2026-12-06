package com.cryptotrading.common.kafka;

import static org.assertj.core.api.Assertions.assertThat;

import io.apicurio.registry.resolver.strategy.ArtifactReference;
import io.apicurio.registry.serde.data.SerdeMetadata;
import io.apicurio.registry.serde.data.SerdeRecord;
import org.junit.jupiter.api.Test;

class DeadLetterAwareTopicIdStrategyTest {

    final DeadLetterAwareTopicIdStrategy<Object> strategy = new DeadLetterAwareTopicIdStrategy<>();

    private ArtifactReference reference(String topic, boolean isKey) {
        return strategy.artifactReference(new SerdeRecord<>(new SerdeMetadata(topic, isKey), new Object()), null);
    }

    @Test
    void topicUsesItsOwnArtifact() {
        assertThat(reference("md.trades", false).getArtifactId()).isEqualTo("md.trades-value");
        assertThat(reference("md.bars.1m", true).getArtifactId()).isEqualTo("md.bars.1m-key");
    }

    @Test
    void deadLetterTopicUsesTheArtifactOfItsSource() {
        ArtifactReference reference = reference("md.trades.DLT", false);

        assertThat(reference.getArtifactId()).isEqualTo("md.trades-value");
        assertThat(reference.getGroupId())
                .isEqualTo(reference("md.trades", false).getGroupId());
        assertThat(reference("order.events.DLT", true).getArtifactId()).isEqualTo("order.events-key");
    }

    @Test
    void deadLetterTopicNames() {
        assertThat(DeadLetterTopics.of("md.quotes")).isEqualTo("md.quotes.DLT");
        assertThat(DeadLetterTopics.sourceOf("md.quotes.DLT")).isEqualTo("md.quotes");
        assertThat(DeadLetterTopics.sourceOf("md.quotes")).isEqualTo("md.quotes");
    }
}
