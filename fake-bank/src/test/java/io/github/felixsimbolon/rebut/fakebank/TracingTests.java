package io.github.felixsimbolon.rebut.fakebank;

import static org.assertj.core.api.Assertions.assertThat;

import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SpanProcessor;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.core.Ordered;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** The bank joins the trace of a caller that sends a W3C traceparent header. */
@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest(properties = "management.tracing.sampling.probability=1.0")
@AutoConfigureMockMvc
@Import(TracingTests.Spans.class)
class TracingTests {

    private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";

    @TestConfiguration(proxyBeanMethods = false)
    static class Spans {

        @Bean
        InMemorySpanExporter spanExporter() {
            return InMemorySpanExporter.create();
        }

        @Bean
        SpanProcessor spanProcessor(InMemorySpanExporter exporter) {
            return SimpleSpanProcessor.create(exporter);
        }

        @Bean
        FilterRegistrationBean<OncePerRequestFilter> logALineInsideTheRequest() {
            var registration = new FilterRegistrationBean<OncePerRequestFilter>(new OncePerRequestFilter() {
                @Override
                protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                        throws ServletException, IOException {
                    LoggerFactory.getLogger("tracing.probe").info("a line written while serving the request");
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

    @BeforeEach
    void clear() {
        spans.reset();
    }

    @Test
    void theLogLineOfARequestCarriesItsTraceId(CapturedOutput output) {
        mvc.get().uri("/charges/none").header("traceparent", "00-" + TRACE_ID + "-00f067aa0ba902b7-01").exchange();

        assertThat(output.getAll()).containsPattern("\\[fake-bank\\] \\[[^\\]]*\\] \\[" + TRACE_ID + "-[0-9a-f]{16}\\]")
                .contains("a line written while serving the request");
    }

    @Test
    void aRequestWithATraceparentIsServedInThatTrace() {
        mvc.post().uri("/charges").contentType(MediaType.APPLICATION_JSON)
                .header("traceparent", "00-" + TRACE_ID + "-00f067aa0ba902b7-01")
                .content("{\"idempotencyKey\": \"trace-1\", \"amount\": 100, \"paymentMethod\": \"tok_ok\"}").exchange();

        assertThat(spans.getFinishedSpanItems()).extracting(SpanData::getTraceId).contains(TRACE_ID);
    }
}
