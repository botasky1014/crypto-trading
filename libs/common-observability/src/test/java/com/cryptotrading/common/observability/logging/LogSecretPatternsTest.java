package com.cryptotrading.common.observability.logging;

import static org.assertj.core.api.Assertions.assertThat;

import com.cryptotrading.common.observability.TestApplication;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/**
 * No credentials in log lines (P8-T03): the patterns of scripts/log-secret-patterns.txt (also used by
 * scripts/check-log-secrets.sh on real log samples) catch known credential shapes, and a request carrying a bearer
 * token, with the web stack's DEBUG logging on, leaves none in the log.
 */
@SpringBootTest(
        classes = TestApplication.class,
        properties = {
            "spring.application.name=sample",
            "logging.level.org.springframework.web=DEBUG",
            "logging.level.org.apache.coyote=DEBUG"
        })
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class LogSecretPatternsTest {

    // Fake values shaped like real ones; none of them is a credential of this project.
    static final String TOKEN = "eyJhbGciOiJSUzI1NiIsInR5cCI6IkpXVCJ9"
            + ".eyJzdWIiOiJ1c2VyLTEiLCJzY29wZSI6Im9wZW5pZCJ9"
            + ".c2lnbmF0dXJlLW9mLWEtZmFrZS10b2tlbi1mb3ItdGVzdHM";

    @Autowired
    MockMvcTester mvc;

    @Test
    void patternsCatchCredentialShapes() throws IOException {
        List<Pattern> patterns = patterns();

        assertThat(matches(patterns, "{\"message\":\"token " + TOKEN + "\"}")).isTrue();
        assertThat(matches(patterns, "Authorization: Bearer abcdefghijklmnopqrstuvwxyz012345"))
                .isTrue();
        assertThat(matches(patterns, "Authorization: Basic c3ZjLW9yZGVyOnNlY3JldHZhbHVl"))
                .isTrue();
        assertThat(matches(patterns, "vault token hvs.CAESIAbcdefghijklmnopqrstuvwxyz"))
                .isTrue();
        assertThat(matches(patterns, "{\"client_secret\":\"s3cretValue123\"}")).isTrue();
        assertThat(matches(patterns, "password=hunter2hunter2")).isTrue();

        assertThat(matches(patterns, "{\"password\":\"******\"}")).isFalse();
        assertThat(matches(patterns, "Order 42 of user 3f1c2a77-8e1b-4a7e-9c5b-0d2f4e6a8b10 cancel requested"))
                .isFalse();
        assertThat(matches(patterns, "{\"trace\":{\"id\":\"6c8bea81e8a49c2a7b2f4fbe84cfe334\"}}"))
                .isFalse();
    }

    @Test
    void requestWithBearerTokenLeavesNoCredentialInTheLog(CapturedOutput output) throws IOException {
        assertThat(mvc.get().uri("/sample/ping?access_token=" + TOKEN).header("Authorization", "Bearer " + TOKEN))
                .hasStatusOk();
        LoggerFactory.getLogger(LogSecretPatternsTest.class).info("request done");

        assertThat(output.getOut()).contains("request done");
        List<Pattern> patterns = patterns();
        assertThat(output.getAll().lines().filter(line -> matches(patterns, line)))
                .isEmpty();
        assertThat(output.getAll()).doesNotContain(TOKEN);
    }

    /**
     * The Nacos client prints its access token (a JWT) when a call to Nacos fails; both Alloy configurations mask it
     * before Loki (P9-T07). The expression is the one of the configurations, applied to such a line.
     */
    @Test
    void alloyMasksTheNacosAccessToken() throws IOException {
        String line = "Send request fail, request = ConfigBatchListenRequest{headers={accessToken=" + TOKEN
                + ", charset=UTF-8}}";
        Pattern quoted = Pattern.compile("stage\\.replace \\{\\s*expression = \"((?:[^\"\\\\]|\\\\.)*)\"");
        for (String property : List.of("alloy-config-compose", "alloy-config-k3d")) {
            String file = Objects.requireNonNull(System.getProperty(property), property + " (set by Gradle)");
            var matcher = quoted.matcher(Files.readString(Path.of(file)));
            assertThat(matcher.find()).as("stage.replace in %s", file).isTrue();
            // The configuration file escapes backslashes in its string literal.
            Pattern expression = Pattern.compile(matcher.group(1).replace("\\\\", "\\"));
            var masked = expression.matcher(line);
            assertThat(masked.find()).as(file).isTrue();
            assertThat(masked.group(1)).as(file).isEqualTo(TOKEN);
        }
    }

    static List<Pattern> patterns() throws IOException {
        Path file = Path.of(Objects.requireNonNull(
                System.getProperty("log-secret-patterns"), "system property log-secret-patterns (set by Gradle)"));
        return Files.readAllLines(file).stream()
                .filter(line -> !line.isBlank() && !line.startsWith("#"))
                .map(Pattern::compile)
                .toList();
    }

    static boolean matches(List<Pattern> patterns, String line) {
        return patterns.stream().anyMatch(p -> p.matcher(line).find());
    }
}
