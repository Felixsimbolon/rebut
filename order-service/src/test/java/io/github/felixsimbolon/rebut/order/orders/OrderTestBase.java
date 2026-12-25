package io.github.felixsimbolon.rebut.order.orders;

import com.jayway.jsonpath.JsonPath;
import io.github.felixsimbolon.rebut.order.OrderTest;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

@OrderTest
abstract class OrderTestBase {

    static final UUID CATEGORY = UUID.fromString("00000000-0000-7000-8000-000000000001");

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JdbcClient jdbc;

    @BeforeEach
    void emptyDatabase() {
        jdbc.sql("TRUNCATE resale_purchase, listing, ticket_transfer, ticket, orders, outbox, inbox").update();
    }

    MvcTestResult post(String buyer, String key, int quantity) {
        return mvc.post().uri("/orders")
                .header("X-Buyer-Id", buyer)
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"categoryId\":\"" + CATEGORY + "\",\"quantity\":" + quantity + "}")
                .exchange();
    }

    UUID place(String buyer, String key, int quantity) {
        return orderIdOf(post(buyer, key, quantity));
    }

    UUID orderIdOf(MvcTestResult result) {
        return UUID.fromString(JsonPath.read(new String(result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8), "$.orderId"));
    }

    MvcTestResult get(UUID orderId, String buyer) {
        return mvc.get().uri("/orders/" + orderId).header("X-Buyer-Id", buyer).exchange();
    }

    long count(String table) {
        return jdbc.sql("SELECT count(*) FROM " + table).query(Long.class).single();
    }
}
