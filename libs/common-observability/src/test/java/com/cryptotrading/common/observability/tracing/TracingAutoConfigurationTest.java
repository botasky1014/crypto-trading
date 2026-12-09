package com.cryptotrading.common.observability.tracing;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationPredicate;
import io.micrometer.observation.tck.TestObservationRegistry;
import io.micrometer.tracing.Tracer;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.http.server.observation.ServerRequestObservationContext;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class TracingAutoConfigurationTest {

    private final TracingAutoConfiguration configuration = new TracingAutoConfiguration();

    @Test
    void childOnlyNamesMatchByPrefix() {
        assertThat(TracingAutoConfiguration.matches("jdbc.query", TracingAutoConfiguration.CHILD_ONLY))
                .isTrue();
        assertThat(TracingAutoConfiguration.matches("redis", TracingAutoConfiguration.CHILD_ONLY))
                .isTrue();
        assertThat(TracingAutoConfiguration.matches("jdbcx", TracingAutoConfiguration.CHILD_ONLY))
                .isFalse();
        assertThat(TracingAutoConfiguration.matches("http.server.requests", List.of("jdbc")))
                .isFalse();
    }

    @Test
    void jdbcIsObservedOnlyInsideAParentObservation() {
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("tracer", Tracer.NOOP);
        ObservationPredicate predicate = configuration.childOnlyObservations(beans.getBeanProvider(Tracer.class));
        TestObservationRegistry registry = TestObservationRegistry.create();

        assertThat(predicate.test("jdbc.query", new Observation.Context())).isFalse();
        assertThat(predicate.test("http.client.requests", new Observation.Context()))
                .isTrue();

        Observation parent = Observation.start("kafka.listener", registry);
        Observation.Context child = new Observation.Context();
        child.setParentObservation(parent);
        assertThat(predicate.test("jdbc.query", child)).isTrue();
        parent.stop();

        // A dropped parent (e.g. a disabled scheduled task observation) is no span.
        Observation.Context underNoop = new Observation.Context();
        underNoop.setParentObservation(Observation.NOOP);
        assertThat(predicate.test("jdbc.connection", underNoop)).isFalse();
    }

    @Test
    void actuatorRequestsAreNotObserved() {
        ObservationPredicate predicate =
                new TracingAutoConfiguration.ServletRequests().actuatorServerRequests(new MockEnvironment());

        assertThat(predicate.test("http.server.requests", request("/actuator/prometheus")))
                .isFalse();
        assertThat(predicate.test("http.server.requests", request("/actuator"))).isFalse();
        assertThat(predicate.test("http.server.requests", request("/api/orders")))
                .isTrue();
        assertThat(predicate.test("http.server.requests", request("/actuatorx")))
                .isTrue();
    }

    private static ServerRequestObservationContext request(String uri) {
        return new ServerRequestObservationContext(
                new MockHttpServletRequest("GET", uri), new MockHttpServletResponse());
    }
}
