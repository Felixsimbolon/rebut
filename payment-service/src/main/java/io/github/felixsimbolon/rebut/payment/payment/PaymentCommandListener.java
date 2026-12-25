package io.github.felixsimbolon.rebut.payment.payment;

import io.github.felixsimbolon.rebut.contracts.Topics;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentCommand;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentCommand.ChargePayment;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentCommand.PayoutSeller;
import io.github.felixsimbolon.rebut.contracts.payment.PaymentCommand.RefundPayment;
import io.github.felixsimbolon.rebut.messaging.Traces;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * If the service crashes while handling a command, Kafka delivers it again. The inbox makes the repeat
 * a no-op once the first transaction has committed; before that, nothing was saved and it starts over.
 */
@Component
class PaymentCommandListener {

    private final JsonMapper json;
    private final ChargeService charges;
    private final RefundService refunds;
    private final PayoutService payouts;
    private final Traces traces;

    PaymentCommandListener(JsonMapper json, ChargeService charges, RefundService refunds, PayoutService payouts,
            Traces traces) {
        this.json = json;
        this.charges = charges;
        this.refunds = refunds;
        this.payouts = payouts;
        this.traces = traces;
    }

    @KafkaListener(topics = Topics.PAYMENT_COMMANDS, groupId = "payment-service")
    void on(String payload, @Header(name = Traces.HEADER, required = false) String traceparent) {
        PaymentCommand command = json.readValue(payload, PaymentCommand.class);
        traces.continueFrom(Topics.PAYMENT_COMMANDS + " process", traceparent, () -> {
            switch (command) {
                case ChargePayment charge -> charges.charge(charge);
                case RefundPayment refund -> refunds.refund(refund);
                case PayoutSeller payout -> payouts.pay(payout);
            }
        });
    }
}
