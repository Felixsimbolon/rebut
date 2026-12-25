package io.github.felixsimbolon.rebut.gateway.stream;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/** Which of this instance's streams follow which order, so one subscription serves them all. */
@Component
class OrderHub {

    private final Map<UUID, Set<Mailbox<String>>> byOrder = new ConcurrentHashMap<>();

    void add(UUID orderId, Mailbox<String> mailbox) {
        byOrder.compute(orderId, (id, followers) -> {
            Set<Mailbox<String>> set = followers == null ? ConcurrentHashMap.newKeySet() : followers;
            set.add(mailbox);
            return set;
        });
    }

    void remove(UUID orderId, Mailbox<String> mailbox) {
        byOrder.computeIfPresent(orderId, (id, followers) -> {
            followers.remove(mailbox);
            return followers.isEmpty() ? null : followers;
        });
    }

    /** Never blocks: it is called on the Redis client's own thread. */
    void deliver(UUID orderId, String status) {
        Set<Mailbox<String>> followers = byOrder.get(orderId);
        if (followers != null) {
            followers.forEach(mailbox -> mailbox.offer(status));
        }
    }
}
