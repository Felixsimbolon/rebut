package io.github.felixsimbolon.rebut.payment.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.github.felixsimbolon.rebut.contracts.payment.PaymentCommand.ChargePayment;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentFailed.Reason;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentRefunded;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentSucceeded;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** The registry is shared by every test class, so each metric is compared with its value before the test. */
class MetricsTests extends PaymentTestBase {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    MeterRegistry registry;

    @Test
    void scrapeShowsOutcomesBankCallsAndCircuitState() {
        double succeeded = outcome("succeeded");
        double declined = outcome("declined");
        double tooLate = outcome("too_late");
        double refunded = outcome("refunded");
        long charged = bankCalls("charge", "charged");
        long declinedCalls = bankCalls("charge", "declined");
        long refunds = bankCalls("refund", "refunded");
        double published = counter("outbox.published");

        UUID paid = UUID.randomUUID();
        send(charge(paid, "tok_ok"));
        awaitEvent(paid, PaymentSucceeded.class);
        UUID refused = UUID.randomUUID();
        send(charge(refused, "tok_decline"));
        awaitFailed(refused, Reason.DECLINED);
        UUID late = UUID.randomUUID();
        send(new ChargePayment(UUID.randomUUID(), late, AMOUNT, TOKEN_OK, clock.instant()));
        awaitFailed(late, Reason.TOO_LATE);
        send(refundCommand(paid));
        awaitEvent(paid, PaymentRefunded.class);
        await().atMost(Duration.ofSeconds(30)).until(() -> counter("outbox.published") >= published + 4);

        String scrape = scrape();

        assertThat(sample(scrape, "payment_outcomes_total", "outcome=\"succeeded\"")).isEqualTo(succeeded + 1);
        assertThat(sample(scrape, "payment_outcomes_total", "outcome=\"declined\"")).isEqualTo(declined + 1);
        assertThat(sample(scrape, "payment_outcomes_total", "outcome=\"too_late\"")).isEqualTo(tooLate + 1);
        assertThat(sample(scrape, "payment_outcomes_total", "outcome=\"refunded\"")).isEqualTo(refunded + 1);
        assertThat(scrape).contains("payment_outcomes_total{application=\"payment-service\",outcome=\"unknown\"}");
        assertThat(scrape).contains("payment_outcomes_total{application=\"payment-service\",outcome=\"bank_unavailable\"}");
        assertThat(sample(scrape, "payment_bank_call_seconds_count", "operation=\"charge\",result=\"charged\""))
                .isEqualTo(charged + 1);
        assertThat(sample(scrape, "payment_bank_call_seconds_count", "operation=\"charge\",result=\"declined\""))
                .isEqualTo(declinedCalls + 1);
        assertThat(sample(scrape, "payment_bank_call_seconds_count", "operation=\"refund\",result=\"refunded\""))
                .isEqualTo(refunds + 1);
        assertThat(sample(scrape, "resilience4j_circuitbreaker_state", "name=\"bank\",state=\"closed\"")).isEqualTo(1);
        assertThat(sample(scrape, "resilience4j_circuitbreaker_state", "name=\"bank\",state=\"open\"")).isZero();
        assertThat(sample(scrape, "outbox_unpublished", "")).isGreaterThanOrEqualTo(0);
        assertThat(sample(scrape, "outbox_oldest_unpublished_age_seconds", "")).isGreaterThanOrEqualTo(0);
        assertThat(scrape).contains("inbox_duplicates_total");
    }

    private double outcome(String outcome) {
        return counter("payment.outcomes", "outcome", outcome);
    }

    private long bankCalls(String operation, String result) {
        Timer timer = registry.find("payment.bank.call").tags("operation", operation, "result", result).timer();
        return timer == null ? 0 : timer.count();
    }

    private double counter(String name, String... tags) {
        var counter = registry.find(name).tags(tags).counter();
        return counter == null ? 0 : counter.count();
    }

    private String scrape() {
        byte[] body = mvc.get().uri("/actuator/prometheus").exchange().getResponse().getContentAsByteArray();
        return new String(body, StandardCharsets.UTF_8);
    }

    /** Value of the first sample of the metric whose labels contain the given text. */
    private static double sample(String scrape, String metric, String labelText) {
        Matcher matcher = Pattern.compile("^" + Pattern.quote(metric) + "(\\{[^}]*\\})? (\\S+)$", Pattern.MULTILINE)
                .matcher(scrape);
        while (matcher.find()) {
            String labels = matcher.group(1) == null ? "" : matcher.group(1);
            if (labels.contains(labelText)) {
                return Double.parseDouble(matcher.group(2));
            }
        }
        throw new AssertionError("No sample of " + metric + " with " + labelText + " in the scrape");
    }
}
