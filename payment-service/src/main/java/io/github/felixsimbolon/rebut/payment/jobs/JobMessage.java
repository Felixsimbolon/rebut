package io.github.felixsimbolon.rebut.payment.jobs;

import java.util.UUID;

/** What travels on RabbitMQ: which payment to look at, and how many times this job has been tried. */
public record JobMessage(UUID orderId, int attempt) {
}
