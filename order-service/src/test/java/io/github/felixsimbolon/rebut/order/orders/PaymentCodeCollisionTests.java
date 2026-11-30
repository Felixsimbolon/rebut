package io.github.felixsimbolon.rebut.order.orders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;

import io.github.felixsimbolon.rebut.contracts.inventory.InventoryEvent.TicketsHeld;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/** A drawn code that is already taken is redrawn inside the same transaction, and the hold still goes through. */
class PaymentCodeCollisionTests extends KafkaTestBase {

    @MockitoSpyBean
    PaymentCodes codes;

    @Test
    void aCollidingCodeIsRedrawnAndTheOrderStillBecomesHeld() {
        Instant expiresAt = Instant.now().plus(10, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.MICROS);
        UUID first = place("alice", "key-" + UUID.randomUUID(), 1);
        UUID second = place("bob", "key-" + UUID.randomUUID(), 1);
        doReturn("0000000000000001", "0000000000000001", "0000000000000001", "0000000000000002").when(codes).next();

        publish(new TicketsHeld(UUID.randomUUID(), first, expiresAt, 100_000L));
        awaitStatus(first, OrderStatus.HELD);
        publish(new TicketsHeld(UUID.randomUUID(), second, expiresAt, 100_000L));
        awaitStatus(second, OrderStatus.HELD);

        assertThat(codeOf(first)).isEqualTo("0000000000000001");
        assertThat(codeOf(second)).isEqualTo("0000000000000002");
    }

    private String codeOf(UUID order) {
        return jdbc.sql("SELECT payment_code FROM orders WHERE id = :id").param("id", order).query(String.class).single();
    }
}
