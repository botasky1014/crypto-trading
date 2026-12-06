package com.cryptotrading.common.kafka;

/**
 * Naming of dead letter topics (design.md 6.2): {@code <topic>.DLT}, same key and partition count as
 * the source topic, created by {@code scripts/kafka-topics.sh}.
 */
public final class DeadLetterTopics {

    public static final String SUFFIX = ".DLT";

    private DeadLetterTopics() {}

    /** Dead letter topic of {@code topic}. */
    public static String of(String topic) {
        return topic + SUFFIX;
    }

    /** The source topic of a dead letter topic, or {@code topic} itself when it is not one. */
    public static String sourceOf(String topic) {
        return topic.endsWith(SUFFIX) ? topic.substring(0, topic.length() - SUFFIX.length()) : topic;
    }
}
