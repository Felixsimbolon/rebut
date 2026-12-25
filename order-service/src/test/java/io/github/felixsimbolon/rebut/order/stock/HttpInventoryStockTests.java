package io.github.felixsimbolon.rebut.order.stock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import io.github.felixsimbolon.rebut.order.stock.InventoryStock.InventoryUnavailable;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Against a throwaway local server, so it needs no Docker. */
class HttpInventoryStockTests {

    private static final UUID CATEGORY = UUID.fromString("00000000-0000-7000-8000-000000000001");

    private HttpServer server;
    private final CountDownLatch release = new CountDownLatch(1);

    @AfterEach
    void stop() {
        release.countDown();
        if (server != null) {
            server.stop(0);
        }
    }

    private HttpInventoryStock inventory(int status, String body, Duration timeout) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/admin/categories/" + CATEGORY + "/available", exchange -> {
            if (status == 0) {
                try {
                    release.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                exchange.close();
                return;
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
            if (bytes.length > 0) {
                exchange.getResponseBody().write(bytes);
            }
            exchange.close();
        });
        server.start();
        return new HttpInventoryStock("http://127.0.0.1:" + server.getAddress().getPort(), timeout);
    }

    @Test
    void readsTheAvailableCount() throws Exception {
        HttpInventoryStock inventory = inventory(200, "{\"categoryId\":\"" + CATEGORY + "\",\"available\":42}",
                Duration.ofSeconds(2));

        assertThat(inventory.available(CATEGORY)).hasValue(42);
    }

    @Test
    void aFieldAddedLaterToTheReplyIsIgnored() throws Exception {
        HttpInventoryStock inventory = inventory(200,
                "{\"categoryId\":\"" + CATEGORY + "\",\"available\":42,\"name\":\"North stand\"}", Duration.ofSeconds(2));

        assertThat(inventory.available(CATEGORY)).hasValue(42);
    }

    @Test
    void aReservedCategoryHasNoCount() throws Exception {
        HttpInventoryStock inventory = inventory(200,
                "{\"categoryId\":\"" + CATEGORY + "\",\"available\":42,\"kind\":\"RESERVED\"}", Duration.ofSeconds(2));

        assertThat(inventory.available(CATEGORY)).isEmpty();
    }

    @Test
    void anUnknownCategoryIsEmpty() throws Exception {
        assertThat(inventory(404, "{}", Duration.ofSeconds(2)).available(CATEGORY)).isEmpty();
    }

    @Test
    void aServerErrorIsUnavailable() throws Exception {
        HttpInventoryStock inventory = inventory(500, "{}", Duration.ofSeconds(2));

        assertThatThrownBy(() -> inventory.available(CATEGORY)).isInstanceOf(InventoryUnavailable.class);
    }

    @Test
    void anAnswerThatNeverComesIsUnavailableAfterTheTimeout() throws Exception {
        HttpInventoryStock inventory = inventory(0, "", Duration.ofMillis(300));

        long started = System.nanoTime();
        assertThatThrownBy(() -> inventory.available(CATEGORY)).isInstanceOf(InventoryUnavailable.class);
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(5));
    }

    @Test
    void aServerThatIsNotThereIsUnavailable() throws Exception {
        HttpInventoryStock inventory = inventory(200, "{}", Duration.ofSeconds(1));
        server.stop(0);

        assertThatThrownBy(() -> inventory.available(CATEGORY)).isInstanceOf(InventoryUnavailable.class);
    }
}
