package io.github.felixsimbolon.rebut.notification;

import io.github.felixsimbolon.rebut.contracts.Queues;
import io.github.felixsimbolon.rebut.contracts.notification.NotificationJob;
import io.github.felixsimbolon.rebut.messaging.Traces;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Any exception here, including unreadable JSON, is retried by the listener container's retry settings
 * and then rejected to the dead letter queue.
 */
@Component
class JobListener {

    private final Notifications notifications;
    private final JsonMapper json;
    private final Traces traces;

    JobListener(Notifications notifications, JsonMapper json, Traces traces) {
        this.notifications = notifications;
        this.json = json;
        this.traces = traces;
    }

    @RabbitListener(queues = Queues.NOTIFICATION_JOBS)
    void on(String body, @Header(name = Traces.HEADER, required = false) String traceparent) {
        NotificationJob job = json.readValue(body, NotificationJob.class);
        traces.continueFrom(Queues.NOTIFICATION_JOBS + " process", traceparent, () -> notifications.send(job));
    }
}
