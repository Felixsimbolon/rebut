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
        @JsonSubTypes.Type(value = PaymentEvent.PaymentRefunded.class, name = "PaymentRefunded"),
        @JsonSubTypes.Type(value = PaymentEvent.PayoutCompleted.class, name = "PayoutCompleted")
})
public sealed interface PaymentEvent extends Message {

    Purpose purpose();

    record PaymentSucceeded(UUID messageId, UUID orderId, Purpose purpose) implements PaymentEvent {

        public PaymentSucceeded {
            purpose = purpose == null ? Purpose.ORDER : purpose;
        }

        public PaymentSucceeded(UUID messageId, UUID orderId) {
            this(messageId, orderId, Purpose.ORDER);
        }
    }

    /** No money moved. */
    record PaymentFailed(UUID messageId, UUID orderId, Reason reason, Purpose purpose) implements PaymentEvent {

        public enum Reason {
            DECLINED,
            /** The bank could not be reached, or said it never received the charge. */
            BANK_UNAVAILABLE,
            /** The hold's deadline had passed before the charge would have started. */
            TOO_LATE
        }

        public PaymentFailed {
            purpose = purpose == null ? Purpose.ORDER : purpose;
        }

        public PaymentFailed(UUID messageId, UUID orderId, Reason reason) {
            this(messageId, orderId, reason, Purpose.ORDER);
        }
    }

    /** The bank did not answer. Payment keeps asking it and sends PaymentSucceeded or PaymentFailed later. */
    record PaymentUnknown(UUID messageId, UUID orderId, Purpose purpose) implements PaymentEvent {

        public PaymentUnknown {
            purpose = purpose == null ? Purpose.ORDER : purpose;
        }

        public PaymentUnknown(UUID messageId, UUID orderId) {
            this(messageId, orderId, Purpose.ORDER);
        }
    }

    record PaymentRefunded(UUID messageId, UUID orderId, Purpose purpose) implements PaymentEvent {

        public PaymentRefunded {
            purpose = purpose == null ? Purpose.ORDER : purpose;
        }

        public PaymentRefunded(UUID messageId, UUID orderId) {
            this(messageId, orderId, Purpose.ORDER);
        }
    }

    /** The bank has paid the seller of a resale. Only resales have payouts. */
    record PayoutCompleted(UUID messageId, UUID orderId) implements PaymentEvent {

        @Override
        public Purpose purpose() {
            return Purpose.RESALE;
        }
    }
}
