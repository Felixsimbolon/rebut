package io.github.felixsimbolon.rebut.fakebank;

import static org.assertj.core.api.Assertions.assertThat;

import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** The setting the tracing override flips decides whether a span exporter exists at all. */
class OtlpExportSwitchTests {

    @Nested
    @SpringBootTest
    class ByDefault {

        @Autowired
        ObjectProvider<OtlpHttpSpanExporter> exporter;

        @Test
        void noSpanExporterIsCreated() {
            assertThat(exporter.getIfAvailable()).isNull();
        }
    }

    @Nested
    @SpringBootTest(properties = {"management.tracing.export.otlp.enabled=true",
            "management.opentelemetry.tracing.export.otlp.endpoint=http://tempo.invalid:4318/v1/traces"})
    class WithTheOverrideSettings {

        @Autowired
        ObjectProvider<OtlpHttpSpanExporter> exporter;

        @Test
        void theOtlpExporterIsCreated() {
            assertThat(exporter.getIfAvailable()).isNotNull();
        }
    }
}
