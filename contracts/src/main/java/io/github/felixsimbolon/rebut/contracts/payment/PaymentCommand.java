package io.github.felixsimbolon.rebut.contracts.payment;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import io.github.felixsimbolon.rebut.contracts.Message;
import java.time.Instant;
import java.util.UUID;

@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
@JsonSubTypes({
        @JsonSubTypes.Type(value = PaymentCommand.ChargePayment.class, name = "ChargePayment"),
        @JsonSubTypes.Type(value = PaymentCommand.RefundPayment.class, name = "RefundPayment")
})
public sealed interface PaymentCommand extends Message {

    /** Payment refuses to start the charge once holdExpiresAt has passed, so no money moves. */
    record ChargePayment(UUID messageId, UUID orderId, long amount, String paymentMethod, Instant holdExpiresAt)
            implements PaymentCommand {
    }

    record RefundPayment(UUID messageId, UUID orderId) implements PaymentCommand {
    }
}
