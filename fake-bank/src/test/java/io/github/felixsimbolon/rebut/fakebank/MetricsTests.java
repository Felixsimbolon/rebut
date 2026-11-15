package io.github.felixsimbolon.rebut.fakebank;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class MetricsTests extends BankTestBase {

    @Test
    void scrapeShowsHttpAndJvmMetricsTaggedWithTheServiceName() {
        charge("order-metrics", 100, "tok_ok");

        byte[] body = mvc.get().uri("/actuator/prometheus").exchange().getResponse().getContentAsByteArray();
        String scrape = new String(body, StandardCharsets.UTF_8);

        assertThat(scrape).contains("http_server_requests_seconds_bucket");
        assertThat(scrape).contains("uri=\"/charges\"");
        assertThat(scrape).contains("jvm_memory_used_bytes");
        assertThat(scrape).contains("application=\"fake-bank\"");
    }
}
