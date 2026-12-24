package io.github.felixsimbolon.rebut.gateway.stream;

import io.github.felixsimbolon.rebut.contracts.Channels;
import io.github.felixsimbolon.rebut.contracts.order.OrderStatusChanged;
import io.github.felixsimbolon.rebut.gateway.RedisUris;
import io.lettuce.core.ClientOptions;
import io.lettuce.core.RedisClient;
import io.lettuce.core.pubsub.RedisPubSubAdapter;
import io.lettuce.core.pubsub.StatefulRedisPubSubConnection;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.data.redis.autoconfigure.DataRedisProperties;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * This instance's one subscription to the orders' status changes. It is opened in the background, so the gateway starts
 * without Redis; once open, the client subscribes again by itself after a reconnect. What is published meanwhile is
 * lost, and the streams find it by reading the order again.
 */
@Component
class OrderStatusSubscriber implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(OrderStatusSubscriber.class);
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(2);
    private static final Duration RETRY_EVERY = Duration.ofSeconds(2);

    private final RedisClient client;
    private final OrderHub hub;
    private final JsonMapper mapper;
    private volatile Thread connecting;
    private volatile boolean stopped;

    OrderStatusSubscriber(DataRedisProperties redis, OrderHub hub, JsonMapper mapper) {
        this.hub = hub;
        this.mapper = mapper;
        client = RedisClient.create(RedisUris.of(redis, CONNECT_TIMEOUT));
        client.setOptions(ClientOptions.builder().autoReconnect(true).build());
    }

    @EventListener(ApplicationReadyEvent.class)
    void start() {
        connecting = Thread.ofVirtual().name("order-status-subscribe").start(this::subscribe);
    }

    private void subscribe() {
        boolean warned = false;
        while (!stopped) {
            StatefulRedisPubSubConnection<String, String> connection = null;
            try {
                connection = client.connectPubSub();
                connection.addListener(new RedisPubSubAdapter<>() {
                    @Override
                    public void message(String channel, String message) {
                        deliver(message);
                    }
                });
                connection.sync().subscribe(Channels.ORDER_STATUS);
                return;
            } catch (RuntimeException e) {
                if (connection != null) {
                    connection.close();
                }
                if (!warned) {
                    warned = true;
                    log.warn("Not subscribed to order status changes yet, trying every {}: {}", RETRY_EVERY,
                            e.toString());
                }
                try {
                    Thread.sleep(RETRY_EVERY);
                } catch (InterruptedException interrupted) {
                    return;
                }
            }
        }
    }

    private void deliver(String message) {
        try {
            OrderStatusChanged change = mapper.readValue(message, OrderStatusChanged.class);
            if (change.orderId() != null && change.status() != null) {
                hub.deliver(change.orderId(), change.status());
            }
        } catch (JacksonException e) {
            log.debug("Ignored a message on {} that is not an order status change", Channels.ORDER_STATUS);
        }
    }

    @Override
    public void destroy() {
        stopped = true;
        if (connecting != null) {
            connecting.interrupt();
        }
        client.shutdown();
    }
}
