package io.github.felixsimbolon.rebut.contracts;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.felixsimbolon.rebut.contracts.payment.PaymentCommand;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentCommand.ChargePayment;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentCommand.PayoutSeller;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentCommand.RefundPayment;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentFailed;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentRefunded;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentSucceeded;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PaymentUnknown;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentEvent.PayoutCompleted;
import io.github.felixsimbolon.rebut.contracts.payment.Purpose;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** Messages written before resale carry no purpose and must still be read as order payments. */
class PurposeCompatibilityTests {

    private static final UUID ID = UUID.fromString("00000000-0000-7000-8000-000000000001");

    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void commandsWithoutAPurposeAreForAnOrder() {
        PaymentCommand charge = command("""
                {"type":"ChargePayment","messageId":"%1$s","orderId":"%1$s","amount":300000,"paymentMethod":"tok_ok",
                 "holdExpiresAt":"2026-12-01T10:00:00Z"}
                """);
        PaymentCommand refund = command("""
                {"type":"RefundPayment","messageId":"%1$s","orderId":"%1$s"}
                """);

        assertThat(charge).isEqualTo(new ChargePayment(ID, ID, 300_000L, "tok_ok", Instant.parse("2026-12-01T10:00:00Z")));
        assertThat(((ChargePayment) charge).purpose()).isEqualTo(Purpose.ORDER);
        assertThat(((RefundPayment) refund).purpose()).isEqualTo(Purpose.ORDER);
    }

    @Test
    void eventsWithoutAPurposeAreForAnOrder() {
        List<String> old = List.of(
                "{\"type\":\"PaymentSucceeded\",\"messageId\":\"%1$s\",\"orderId\":\"%1$s\"}",
                "{\"type\":\"PaymentFailed\",\"messageId\":\"%1$s\",\"orderId\":\"%1$s\",\"reason\":\"DECLINED\"}",
                "{\"type\":\"PaymentUnknown\",\"messageId\":\"%1$s\",\"orderId\":\"%1$s\"}",
                "{\"type\":\"PaymentRefunded\",\"messageId\":\"%1$s\",\"orderId\":\"%1$s\"}");

        assertThat(old.stream().map(this::event).map(PaymentEvent::purpose)).containsOnly(Purpose.ORDER);
    }

    @Test
    void aResalePurposeSurvivesTheRoundTrip() {
        List<PaymentEvent> events = List.of(new PaymentSucceeded(ID, ID, Purpose.RESALE),
                new PaymentFailed(ID, ID, PaymentFailed.Reason.TOO_LATE, Purpose.RESALE),
                new PaymentUnknown(ID, ID, Purpose.RESALE), new PaymentRefunded(ID, ID, Purpose.RESALE),
                new PayoutCompleted(ID, ID));
        for (PaymentEvent event : events) {
            PaymentEvent back = json.readValue(json.writerFor(PaymentEvent.class).writeValueAsString(event),
                    PaymentEvent.class);
            assertThat(back).isEqualTo(event);
            assertThat(back.purpose()).isEqualTo(Purpose.RESALE);
        }
        for (PaymentCommand command : List.of(
                new ChargePayment(ID, ID, 5, "tok_ok", Instant.EPOCH, Purpose.RESALE),
                new RefundPayment(ID, ID, Purpose.RESALE), new PayoutSeller(ID, ID, 5, "user-9"))) {
            assertThat(json.readValue(json.writerFor(PaymentCommand.class).writeValueAsString(command),
                    PaymentCommand.class)).isEqualTo(command);
        }
    }

    private PaymentCommand command(String template) {
        return json.readValue(template.formatted(ID), PaymentCommand.class);
    }

    private PaymentEvent event(String template) {
        return json.readValue(template.formatted(ID), PaymentEvent.class);
    }
}
