package io.github.felixsimbolon.rebut.demo;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class PrometheusTests {

    private static final String PAGE = """
            # HELP gateway_ratelimit_decisions_total Rate limit decisions
            # TYPE gateway_ratelimit_decisions_total counter
            gateway_ratelimit_decisions_total{application="gateway",bucket="write",outcome="allowed"} 12.0
            gateway_ratelimit_decisions_total{application="gateway",bucket="write",outcome="limited"} 7.0
            gateway_ratelimit_decisions_total{application="gateway",bucket="read",outcome="limited"} 3.0
            gateway_failopen_total 0.0
            not a sample
            """;

    @Test
    void sumsEverySampleOfAName() {
        assertThat(Prometheus.parse(PAGE).sum("gateway_ratelimit_decisions_total")).isEqualTo(22.0);
    }

    @Test
    void labelFragmentsNarrowTheSum() {
        Prometheus page = Prometheus.parse(PAGE);

        assertThat(page.sum("gateway_ratelimit_decisions_total", "outcome=\"limited\"")).isEqualTo(10.0);
        assertThat(page.sum("gateway_ratelimit_decisions_total", "outcome=\"limited\"", "bucket=\"read\"")).isEqualTo(3.0);
    }

    @Test
    void aMetricWithoutLabelsAndAMissingOneBothWork() {
        Prometheus page = Prometheus.parse(PAGE);

        assertThat(page.sum("gateway_failopen_total")).isZero();
        assertThat(page.sum("nothing_here")).isZero();
    }

    @Test
    void hasTellsAZeroFromAMissingMetric() {
        Prometheus page = Prometheus.parse(PAGE);

        assertThat(page.has("gateway_failopen_total")).isTrue();
        assertThat(page.has("nothing_here")).isFalse();
    }
}
