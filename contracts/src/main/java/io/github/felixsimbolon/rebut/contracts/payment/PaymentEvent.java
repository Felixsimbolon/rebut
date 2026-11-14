package io.github.felixsimbolon.rebut.contracts.payment;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import io.github.felixsimbolon.rebut.contracts.Message;
import java.util.UUID;

@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
@JsonSubTypes({
        @JsonSubTypes.Type(value = PaymentEvent.PaymentSucceeded.class, name = "PaymentSucceeded"),
        @JsonSubTypes.Type(value = PaymentEvent.PaymentFailed.class, name = "PaymentFailed"),
        @JsonSubTypes.Type(value = PaymentEvent.PaymentUnknown.class, name = "PaymentUnknown"),
        @JsonSubTypes.Type(value = PaymentEvent.PaymentRefunded.class, name = "PaymentRefunded")
})
public sealed interface PaymentEvent extends Message {

    record PaymentSucceeded(UUID messageId, UUID orderId) implements PaymentEvent {
    }

    /** No money moved. */
    record PaymentFailed(UUID messageId, UUID orderId, Reason reason) implements PaymentEvent {

        public enum Reason {
            DECLINED,
            /** The bank could not be reached, or said it never received the charge. */
            BANK_UNAVAILABLE,
            /** The hold's deadline had passed before the charge would have started. */
            TOO_LATE
        }
    }

    /** The bank did not answer. Payment keeps asking it and sends PaymentSucceeded or PaymentFailed later. */
    record PaymentUnknown(UUID messageId, UUID orderId) implements PaymentEvent {
    }

    record PaymentRefunded(UUID messageId, UUID orderId) implements PaymentEvent {
    }
}
