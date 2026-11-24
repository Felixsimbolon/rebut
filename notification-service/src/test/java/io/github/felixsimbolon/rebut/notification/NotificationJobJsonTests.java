package io.github.felixsimbolon.rebut.notification;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.felixsimbolon.rebut.contracts.notification.NotificationJob;
import io.github.felixsimbolon.rebut.contracts.notification.NotificationJob.Kind;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** What Order writes into the outbox and Notification reads off the queue. */
class NotificationJobJsonTests {

    private final JsonMapper json = JsonMapper.builder().build();
    private final UUID order = UUID.randomUUID();
    private final UUID category = UUID.randomUUID();

    @Test
    void aJobWithAnAddressSurvivesTheRoundTrip() {
        NotificationJob job = new NotificationJob(UUID.randomUUID(), order, "you-1", Kind.CONFIRMED,
                Instant.parse("2026-11-24T10:15:30Z"), category, 2, "visitor@example.com");

        assertThat(json.readValue(json.writeValueAsString(job), NotificationJob.class)).isEqualTo(job);
    }

    @Test
    void theNewFieldsAreWrittenUnderTheirOwnNames() {
        NotificationJob job = new NotificationJob(UUID.randomUUID(), order, "you-1", Kind.REFUNDED, Instant.now(),
                category, 3, "visitor@example.com");

        var tree = json.readTree(json.writeValueAsString(job));

        assertThat(tree.path("email").asString()).isEqualTo("visitor@example.com");
        assertThat(tree.path("categoryId").asString()).isEqualTo(category.toString());
        assertThat(tree.path("quantity").asInt()).isEqualTo(3);
    }

    @Test
    void aJobWithoutAnAddressReadsBackWithNone() {
        NotificationJob job = new NotificationJob(UUID.randomUUID(), order, "alice", Kind.EXPIRED, Instant.now(),
                category, 2, null);

        NotificationJob read = json.readValue(json.writeValueAsString(job), NotificationJob.class);

        assertThat(read.email()).isNull();
    }

    @Test
    void aJobQueuedBeforeTheNewFieldsExistedStillReads() {
        String old = "{\"messageId\":\"" + UUID.randomUUID() + "\",\"orderId\":\"" + order + "\",\"buyerId\":\"alice\","
                + "\"kind\":\"CONFIRMED\",\"occurredAt\":\"2026-11-24T10:15:30Z\"}";

        NotificationJob read = json.readValue(old, NotificationJob.class);

        assertThat(read.orderId()).isEqualTo(order);
        assertThat(read.email()).isNull();
        assertThat(read.categoryId()).isNull();
        assertThat(read.quantity()).isNull();
    }
}
