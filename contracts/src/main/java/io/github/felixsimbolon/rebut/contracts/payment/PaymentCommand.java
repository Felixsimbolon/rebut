package io.github.felixsimbolon.rebut.contracts.payment;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import io.github.felixsimbolon.rebut.contracts.Message;
import java.time.Instant;
import java.util.UUID;

@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
@JsonSubTypes({
        @JsonSubTypes.Type(value = PaymentCommand.ChargePayment.class, name = "ChargePayment"),
        @JsonSubTypes.Type(value = PaymentCommand.RefundPayment.class, name = "RefundPayment"),
        @JsonSubTypes.Type(value = PaymentCommand.PayoutSeller.class, name = "PayoutSeller")
})
public sealed interface PaymentCommand extends Message {

    /** Payment refuses to start the charge once holdExpiresAt has passed, so no money moves. */
    record ChargePayment(UUID messageId, UUID orderId, long amount, String paymentMethod, Instant holdExpiresAt,
            Purpose purpose) implements PaymentCommand {

        public ChargePayment {
            purpose = purpose == null ? Purpose.ORDER : purpose;
        }

        public ChargePayment(UUID messageId, UUID orderId, long amount, String paymentMethod, Instant holdExpiresAt) {
            this(messageId, orderId, amount, paymentMethod, holdExpiresAt, Purpose.ORDER);
        }
    }

    record RefundPayment(UUID messageId, UUID orderId, Purpose purpose) implements PaymentCommand {

        public RefundPayment {
            purpose = purpose == null ? Purpose.ORDER : purpose;
        }

        public RefundPayment(UUID messageId, UUID orderId) {
            this(messageId, orderId, Purpose.ORDER);
        }
    }

    /** Pays the seller of a resold ticket. orderId is the resale purchase's id, which is also the bank's key. */
    record PayoutSeller(UUID messageId, UUID orderId, long amount, String payee) implements PaymentCommand {
    }
}
