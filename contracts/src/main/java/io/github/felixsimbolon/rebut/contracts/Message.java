package io.github.felixsimbolon.rebut.contracts;

import java.util.UUID;

/**
 * Every message carries its own id, which receivers record to skip repeats,
 * and the order it belongs to, which is also its Kafka key so one order's messages stay in sequence.
 */
public interface Message {

    UUID messageId();

    UUID orderId();
}
