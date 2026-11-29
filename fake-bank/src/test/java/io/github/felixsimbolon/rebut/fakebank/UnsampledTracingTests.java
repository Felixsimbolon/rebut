package io.github.felixsimbolon.rebut.fakebank;

import static org.assertj.core.api.Assertions.assertThat;

import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SpanProcessor;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.Ordered;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.web.filter.OncePerRequestFilter;

/** With sampling at the default of 0 nothing is recorded, yet the trace id is still in the log context. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(UnsampledTracingTests.Probe.class)
class UnsampledTracingTests {

    @TestConfiguration(proxyBeanMethods = false)
    static class Probe {

        static final AtomicReference<String> TRACE_ID = new AtomicReference<>();

        @Bean
        InMemorySpanExporter spanExporter() {
            return InMemorySpanExporter.create();
        }

        @Bean
        SpanProcessor spanProcessor(InMemorySpanExporter exporter) {
            return SimpleSpanProcessor.create(exporter);
        }

        @Bean
        FilterRegistrationBean<OncePerRequestFilter> readTraceIdFromLogContext() {
            var registration = new FilterRegistrationBean<OncePerRequestFilter>(new OncePerRequestFilter() {
                @Override
                protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                        throws ServletException, IOException {
                    TRACE_ID.set(MDC.get("traceId"));
                    chain.doFilter(request, response);
                }
            });
            registration.setOrder(Ordered.LOWEST_PRECEDENCE);
            return registration;
        }
    }

    @Autowired
    MockMvcTester mvc;

    @Autowired
    InMemorySpanExporter spans;

    @Test
    void noSpanIsRecordedButTheTraceIdIsInTheLogContext() {
        mvc.get().uri("/charges/none").exchange();

        assertThat(spans.getFinishedSpanItems()).isEmpty();
        assertThat(Probe.TRACE_ID.get()).matches("[0-9a-f]{32}");
    }
}
