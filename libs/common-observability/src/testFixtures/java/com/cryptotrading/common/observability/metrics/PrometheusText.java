package com.cryptotrading.common.observability.metrics;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** A minimal parser of the Prometheus text format, as /actuator/prometheus writes it (tests only). */
public final class PrometheusText {

    private static final Pattern SAMPLE = Pattern.compile("([a-zA-Z_:][a-zA-Z0-9_:]*)(?:\\{(.*?)})?\\s+\\S+.*");
    private static final Pattern LABEL = Pattern.compile("([a-zA-Z_][a-zA-Z0-9_]*)=\"((?:[^\"\\\\]|\\\\.)*)\"");
    private static final Pattern SPACE = Pattern.compile(" ");
    private static final List<String> SUFFIXES = List.of("_bucket", "_count", "_sum", "_created");

    /** One sample line: its own name (e.g. {@code x_bucket}) and labels. */
    public record Sample(String name, Map<String, String> labels) {}

    /** A metric family: the {@code # TYPE} name and type and its samples. */
    public record Family(String name, String type, List<Sample> samples) {

        /** Label names of the samples, without {@code le} (histogram buckets). */
        public Set<Set<String>> labelSets() {
            Set<Set<String>> sets = new java.util.HashSet<>();
            for (Sample sample : samples) {
                Set<String> names = new java.util.HashSet<>(sample.labels().keySet());
                names.remove("le");
                sets.add(Set.copyOf(names));
            }
            return sets;
        }
    }

    private PrometheusText() {}

    /** The families of a scrape, by name. */
    public static Map<String, Family> parse(String text) {
        Map<String, Family> families = new LinkedHashMap<>();
        for (String line : text.lines().toList()) {
            if (line.startsWith("# TYPE ")) {
                List<String> parts = SPACE.splitAsStream(line).toList();
                families.put(parts.get(2), new Family(parts.get(2), parts.get(3), new ArrayList<>()));
                continue;
            }
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            Matcher sample = SAMPLE.matcher(line);
            if (!sample.matches()) {
                continue;
            }
            String name = sample.group(1);
            Family family = family(families, name);
            if (family == null) {
                continue;
            }
            Map<String, String> labels = new LinkedHashMap<>();
            String labelText = sample.group(2);
            if (labelText != null) {
                Matcher label = LABEL.matcher(labelText);
                while (label.find()) {
                    labels.put(label.group(1), label.group(2));
                }
            }
            family.samples().add(new Sample(name, labels));
        }
        return families;
    }

    private static @Nullable Family family(Map<String, Family> families, String sampleName) {
        Family family = families.get(sampleName);
        if (family != null) {
            return family;
        }
        for (String suffix : SUFFIXES) {
            if (sampleName.endsWith(suffix)) {
                Family base = families.get(sampleName.substring(0, sampleName.length() - suffix.length()));
                if (base != null) {
                    return base;
                }
            }
        }
        return null;
    }
}
