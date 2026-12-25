package io.github.felixsimbolon.rebut.gateway.waitingroom;

import io.github.felixsimbolon.rebut.gateway.stream.Mailbox;
import jakarta.annotation.PreDestroy;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * The queue streams this instance holds. Once per admission tick it reads all their places from Redis in one pipeline
 * and hands each stream its own. The read is the poll's, so an open stream keeps its buyer's place as polling does.
 */
@Component
class QueueWatchers {

    private static final Logger log = LoggerFactory.getLogger(QueueWatchers.class);

    /** One open stream; two streams of the same buyer are two watchers. */
    static final class Watcher {

        private final RoomStore.Look look;
        private final Mailbox<QueueHandler.View> mailbox;

        private Watcher(RoomStore.Look look, Mailbox<QueueHandler.View> mailbox) {
            this.look = look;
            this.mailbox = mailbox;
        }
    }

    private final RoomStore store;
    private final QueueHandler queue;
    private final long tickMillis;
    private final Set<Watcher> watchers = ConcurrentHashMap.newKeySet();
    // Its own thread, so that many streams or a slow reply here never hold up the admitter.
    private final ScheduledExecutorService ticker =
            Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().name("queue-streams").factory());

    QueueWatchers(RoomStore store, QueueHandler queue, WaitingRoomProperties properties) {
        this.store = store;
        this.queue = queue;
        this.tickMillis = properties.tick().toMillis();
    }

    @EventListener(ApplicationReadyEvent.class)
    void start() {
        ticker.scheduleWithFixedDelay(this::tick, tickMillis, tickMillis, TimeUnit.MILLISECONDS);
    }

    @PreDestroy
    void stop() {
        ticker.shutdownNow();
    }

    Watcher add(RoomStore.Look look, Mailbox<QueueHandler.View> mailbox) {
        Watcher watcher = new Watcher(look, mailbox);
        watchers.add(watcher);
        return watcher;
    }

    /** Null is ignored: a stream that ended at once never had a watcher. */
    void remove(Watcher watcher) {
        if (watcher != null) {
            watchers.remove(watcher);
        }
    }

    private void tick() {
        if (watchers.isEmpty()) {
            return;
        }
        try {
            List<Watcher> batch = List.copyOf(watchers);
            List<RoomStore.Entry> entries = store.look(batch.stream().map(watcher -> watcher.look).toList());
            for (int i = 0; i < batch.size(); i++) {
                batch.get(i).mailbox.offer(queue.answer(entries.get(i)));
            }
        } catch (RoomUnavailable e) {
            // Counted and logged by the store; the streams stay open and the next tick tries again.
        } catch (RuntimeException e) {
            // Thrown out of here it would cancel the schedule for good.
            log.error("Could not tell the queue streams their places", e);
        }
    }
}
