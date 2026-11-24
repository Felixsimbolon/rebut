package io.github.felixsimbolon.rebut.notification;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Against a throwaway local server, so it needs no Docker. */
class InventoryCategoryNamesTests {

    private static final UUID CATEGORY = UUID.fromString("00000000-0000-7000-8000-000000000001");

    private HttpServer server;

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    private InventoryCategoryNames names(int status, String body) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/admin/categories/" + CATEGORY + "/available", exchange -> {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        return new InventoryCategoryNames(new NotificationProperties("tickets@rebut.local",
                "http://127.0.0.1:" + server.getAddress().getPort(), Duration.ofSeconds(2)));
    }

    @Test
    void readsTheNameAndIgnoresTheOtherFields() throws Exception {
        InventoryCategoryNames names = names(200, "{\"categoryId\":\"" + CATEGORY + "\",\"available\":7,\"name\":\"North stand\"}");

        assertThat(names.nameOf(CATEGORY)).contains("North stand");
    }

    @Test
    void anUnknownCategoryHasNoName() throws Exception {
        assertThat(names(404, "{}").nameOf(CATEGORY)).isEmpty();
    }

    @Test
    void aReplyWithoutANameHasNoName() throws Exception {
        assertThat(names(200, "{\"categoryId\":\"" + CATEGORY + "\",\"available\":7}").nameOf(CATEGORY)).isEmpty();
    }

    @Test
    void anInventoryThatIsNotThereHasNoNameAndNothingIsThrown() throws Exception {
        InventoryCategoryNames names = names(200, "{}");
        server.stop(0);

        assertThat(names.nameOf(CATEGORY)).isEmpty();
    }

    @Test
    void noCategoryIdMeansNoLookup() throws Exception {
        assertThat(names(200, "{}").nameOf(null)).isEmpty();
    }
}
