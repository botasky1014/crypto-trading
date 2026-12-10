package com.cryptotrading.common.observability.metrics;

import com.cryptotrading.common.observability.metrics.MetricCatalog.Metric;
import com.cryptotrading.common.observability.metrics.PrometheusText.Family;
import com.cryptotrading.common.observability.metrics.PrometheusText.Sample;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Checks of a scraped metric family against {@link MetricCatalog} (tests only). */
public final class MetricRules {

    /**
     * Families whose label values are per-process ids by design: the Kafka client and Streams metrics name the client
     * ({@code client_id}, {@code spring_id}), the Streams process and its threads ({@code process_id},
     * {@code thread_id}), and Spring Kafka's listener metrics the consumer group
     * ({@code messaging_kafka_consumer_group}); market-data's push and strategy's listeners use a random group per instance
     * (design.md 7.3 / 5.7.2). A value changes only when the process restarts, never per user or order. Forbidden
     * label names are still checked.
     */
    public static final List<String> PROCESS_SCOPED_PREFIXES = List.of("kafka_", "spring_kafka_");

    /** Histogram bucket and summary quantile bounds. */
    private static final Set<String> BOUNDS = Set.of("le", "quantile");

    private MetricRules() {}

    /** What is wrong with the family {@code family} of catalog metric {@code metric}; empty when it matches. */
    public static List<String> violations(Metric metric, Family family) {
        List<String> problems = new ArrayList<>();
        if (!metric.type().prometheus().equals(family.type())) {
            problems.add(metric.name() + ": type " + family.type() + ", expected "
                    + metric.type().prometheus());
        }
        for (Set<String> labels : family.labelSets()) {
            Set<String> own = new HashSet<>(labels);
            own.removeAll(MetricCatalog.COMMON_TAGS);
            boolean ok = metric.exactLabels() ? own.equals(metric.labels()) : own.containsAll(metric.labels());
            if (!ok) {
                problems.add(metric.name() + ": labels " + sorted(own) + ", expected " + sorted(metric.labels())
                        + (metric.exactLabels() ? "" : " (at least)"));
            }
        }
        return problems;
    }

    /** Labels that carry a per-user or per-order value: a forbidden name, or a value that looks like an id. */
    public static List<String> highCardinality(Family family) {
        List<String> problems = new ArrayList<>();
        for (Sample sample : family.samples()) {
            sample.labels().forEach((name, value) -> {
                if (MetricCatalog.FORBIDDEN_LABELS.contains(name.toLowerCase(Locale.ROOT))) {
                    problems.add(family.name() + ": label " + name);
                } else if (PROCESS_SCOPED_PREFIXES.stream().noneMatch(family.name()::startsWith)
                        && !BOUNDS.contains(name)
                        && !MetricCatalog.COMMON_TAGS.contains(name)
                        && MetricCatalog.ID_LIKE_VALUE.matcher(value).matches()) {
                    problems.add(family.name() + ": label " + name + " has an id-like value " + value);
                }
            });
        }
        return problems.stream().distinct().toList();
    }

    private static List<String> sorted(Set<String> labels) {
        return labels.stream().sorted().toList();
    }
}
