package com.cryptotrading.common.observability.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import com.cryptotrading.common.observability.metrics.MetricCatalog.Metric;
import com.cryptotrading.common.observability.metrics.PrometheusText.Family;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * design.md 9.3 against the running services (P8-T04, {@code ./gradlew :libs:common-observability:metricsCheck}):
 * scrapes {@code /actuator/prometheus} of every Prometheus target in {@code deploy/compose/prometheus/targets/}
 * that answers, and checks that each metric of {@link MetricCatalog} is exported by its services with the expected
 * type and labels, and that no metric of any service has a per-user or per-order label.
 */
class LiveMetricsCheck {

    private static final Pattern TARGET = Pattern.compile("\"host\\.docker\\.internal:(\\d+)\"");

    private final HttpClient http =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();

    @Test
    void runningServicesExportTheDesignMetrics() throws IOException {
        // application -> the families of each of its running instances
        Map<String, List<Map<String, Family>>> byApplication = new TreeMap<>();
        Set<Integer> down = new TreeSet<>();
        for (int port : ports()) {
            String scrape = scrape(port);
            if (scrape == null) {
                down.add(port);
                continue;
            }
            Map<String, Family> families = PrometheusText.parse(scrape);
            byApplication
                    .computeIfAbsent(application(families, port), a -> new ArrayList<>())
                    .add(families);
        }
        System.out.printf("Scraped %s; not running: %s%n", byApplication.keySet(), down);

        List<String> problems = new ArrayList<>();
        for (Metric metric : MetricCatalog.DESIGN) {
            List<Map<String, Family>> owners = metric.applications().stream()
                    .flatMap(app -> byApplication.getOrDefault(app, List.of()).stream())
                    .toList();
            if (owners.isEmpty()) {
                problems.add(metric.name() + ": none of " + metric.applications() + " is running");
                continue;
            }
            List<Family> exported = owners.stream()
                    .map(families -> families.get(metric.name()))
                    .filter(Objects::nonNull)
                    .toList();
            if (exported.isEmpty()) {
                problems.add(metric.name() + ": not exported by " + metric.applications());
            }
            exported.forEach(family -> problems.addAll(MetricRules.violations(metric, family)));
        }
        byApplication.forEach((app, instances) -> instances.forEach(families -> families.values()
                .forEach(family ->
                        MetricRules.highCardinality(family).forEach(problem -> problems.add(app + " " + problem)))));

        assertThat(problems.stream().distinct().toList()).isEmpty();
    }

    private static List<Integer> ports() throws IOException {
        Path targets = Path.of(Objects.requireNonNull(
                System.getProperty("prometheus-targets"), "system property prometheus-targets (set by Gradle)"));
        List<Integer> ports = new ArrayList<>();
        try (Stream<Path> files = Files.list(targets)) {
            for (Path file :
                    files.filter(f -> f.toString().endsWith(".json")).sorted().toList()) {
                Matcher target = TARGET.matcher(Files.readString(file));
                while (target.find()) {
                    ports.add(Integer.parseInt(target.group(1)));
                }
            }
        }
        return ports;
    }

    private @org.jspecify.annotations.Nullable String scrape(int port) {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/actuator/prometheus"))
                .timeout(Duration.ofSeconds(5))
                .build();
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            return response.statusCode() == 200 ? response.body() : null;
        } catch (IOException e) {
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    private static String application(Map<String, Family> families, int port) {
        return families.values().stream()
                .flatMap(family -> family.samples().stream())
                .map(sample -> sample.labels().get("application"))
                .filter(Objects::nonNull)
                .findFirst()
                .orElse("port-" + port);
    }
}
