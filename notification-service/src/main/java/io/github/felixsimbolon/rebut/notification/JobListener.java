package io.github.felixsimbolon.rebut.notification;

import io.github.felixsimbolon.rebut.contracts.Queues;
import io.github.felixsimbolon.rebut.contracts.notification.NotificationJob;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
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

    JobListener(Notifications notifications, JsonMapper json) {
        this.notifications = notifications;
        this.json = json;
    }

    @RabbitListener(queues = Queues.NOTIFICATION_JOBS)
    void on(String body) {
        notifications.send(json.readValue(body, NotificationJob.class));
    }
}
