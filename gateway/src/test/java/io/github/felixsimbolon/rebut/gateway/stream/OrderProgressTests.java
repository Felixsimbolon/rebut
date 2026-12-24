package io.github.felixsimbolon.rebut.gateway.stream;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class OrderProgressTests {

    private final OrderProgress progress = new OrderProgress();

    @Test
    void theFirstStatusIsAlwaysNews() {
        assertThat(progress.pushedIsNews("PENDING")).isTrue();
        assertThat(progress.readIsNews("PENDING")).isTrue();
        assertThat(progress.finished()).isFalse();
    }

    @Test
    void theSameStatusIsSentOnce() {
        progress.sent("HELD");

        assertThat(progress.pushedIsNews("HELD")).isFalse();
        assertThat(progress.readIsNews("HELD")).isFalse();
    }

    @Test
    void aPushedStatusBehindTheOneSentIsIgnored() {
        progress.sent("PAYING");

        assertThat(progress.pushedIsNews("HELD")).isFalse();
        assertThat(progress.pushedIsNews("PENDING")).isFalse();
        assertThat(progress.pushedIsNews("CONFIRMING")).isTrue();
    }

    @Test
    void aPaidOrderThatExpiredStillReachesItsRefund() {
        progress.sent("EXPIRED");

        assertThat(progress.pushedIsNews("REFUND_PENDING")).isTrue();
    }

    @Test
    void theStreamEndsOnATerminalStatusOnly() {
        for (String status : List.of("PENDING", "HELD", "PAYING", "PAYMENT_CHECKING", "CONFIRMING", "REFUND_PENDING")) {
            progress.sent(status);
            assertThat(progress.finished()).as(status).isFalse();
        }
        for (String status : List.of("CONFIRMED", "CANCELLED", "EXPIRED", "FAILED", "REFUNDED", "SOLD_OUT",
                "PAYMENT_FAILED")) {
            progress.sent(status);
            assertThat(progress.finished()).as(status).isTrue();
        }
    }

    /** Fails when the order service gains a status this gateway has not been told about. */
    @Test
    void everyStatusOfTheOrderServiceIsKnown() {
        assertThat(List.of("PENDING", "HELD", "SOLD_OUT", "FAILED", "EXPIRED", "PAYING", "PAYMENT_CHECKING",
                "CONFIRMING", "CONFIRMED", "PAYMENT_FAILED", "REFUND_PENDING", "REFUNDED", "CANCELLED"))
                .allMatch(OrderProgress::known);
        assertThat(OrderProgress.known("SOMETHING_NEW")).isFalse();
    }
}
