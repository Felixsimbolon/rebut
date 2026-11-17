package io.github.felixsimbolon.rebut.messaging;

import java.util.List;

/**
 * Sends outbox jobs to RabbitMQ. Kept free of AMQP types so a service without RabbitMQ on its
 * classpath can still load the publisher.
 */
public interface RabbitSender {

    record Job(String queue, String body) {
    }

    /**
     * Returns only after the broker has confirmed every job and routed it to a queue.
     *
     * @throws RuntimeException if any job is refused, unroutable or unconfirmed in time, or the broker is unreachable
     */
    void sendAll(List<Job> jobs);
}
