package com.cryptotrading.common.observability.logging;

import static org.assertj.core.api.Assertions.assertThat;

import com.cryptotrading.common.observability.TestApplication;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.tracing.test.autoconfigure.AutoConfigureTracing;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The fixed log fields of design.md 9.5 in the ECS JSON line (P8-T03). */
@SpringBootTest(classes = TestApplication.class, properties = "spring.application.name=sample")
@AutoConfigureTracing
@ExtendWith(OutputCaptureExtension.class)
class EcsLogFieldsTest {

    @Autowired
    Tracer tracer;

    @Test
    void lineCarriesServiceTraceSpanUserAndOrder(CapturedOutput output) {
        Span span = tracer.nextSpan().name("fields").start();
        try (Tracer.SpanInScope ignored = tracer.withSpan(span);
                var user = LogFields.userId("user-1");
                var order = LogFields.orderId(42)) {
            LoggerFactory.getLogger(EcsLogFieldsTest.class).info("log-fields-check");
        } finally {
            span.end();
        }

        JsonNode line = line(output, "log-fields-check");
        assertThat(line.at("/service/name").asString()).isEqualTo("sample");
        assertThat(line.at("/trace/id").asString()).isEqualTo(span.context().traceId());
        assertThat(line.at("/span/id").asString()).isEqualTo(span.context().spanId());
        assertThat(line.at("/user/id").asString()).isEqualTo("user-1");
        assertThat(line.at("/order/id").asString()).isEqualTo("42");
        // Micrometer's default keys are not written besides the ECS ones.
        assertThat(line.has("traceId")).isFalse();
    }

    @Test
    void fieldsAreOnlyThereWhileSet(CapturedOutput output) {
        try (var order = LogFields.orderId(7)) {
            LoggerFactory.getLogger(EcsLogFieldsTest.class).info("inside-order");
        }
        LoggerFactory.getLogger(EcsLogFieldsTest.class).info("outside-order");

        assertThat(line(output, "inside-order").at("/order/id").asString()).isEqualTo("7");
        JsonNode outside = line(output, "outside-order");
        assertThat(outside.has("order")).isFalse();
        assertThat(outside.has("trace")).isFalse();
    }

    private static JsonNode line(CapturedOutput output, String message) {
        String json = output.getOut()
                .lines()
                .filter(l -> l.startsWith("{") && l.contains("\"" + message + "\""))
                .findFirst()
                .orElseThrow();
        return JsonMapper.builder().build().readTree(json);
    }
}
