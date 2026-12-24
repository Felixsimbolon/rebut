package io.github.felixsimbolon.rebut.e2e.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** A real account, from logging in to holding a ticket, with no help from the test key. */
@Tag("system")
@Tag("smoke")
class SmokeIdentityFlowTest {

    @Test
    void aPersonLogsInAndPlacesAnOrder() {
        Rest.Category category = Rest.createCategory(5);
        Identity person = new Identity();
        person.signUp().then().statusCode(201);

        String accessToken = person.logIn(Identity.PASSWORD).then().statusCode(200).extract().path("accessToken");
        String orderId = Identity.place(accessToken, category.categoryId())
                .then().statusCode(202).extract().path("orderId");

        await().atMost(Duration.ofSeconds(45)).pollInterval(Duration.ofMillis(500)).untilAsserted(() ->
                assertThat((String) Identity.bearer(accessToken).get("/orders/{id}", UUID.fromString(orderId))
                        .path("status")).isEqualTo("HELD"));
    }
}
