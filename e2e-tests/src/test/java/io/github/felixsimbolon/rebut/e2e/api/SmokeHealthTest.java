package io.github.felixsimbolon.rebut.e2e.api;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;

import io.github.felixsimbolon.rebut.e2e.Stack;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Actuator health of every part the compose files publish. The gateway's is on its management port, not the public one. */
@Tag("system")
@Tag("smoke")
class SmokeHealthTest {

    @ParameterizedTest(name = "{0} is UP")
    @CsvSource({"gateway", "identity", "inventory", "order", "payment", "notification", "fake-bank"})
    void actuatorHealthIsUp(String part) {
        String base = switch (part) {
            case "gateway" -> Stack.GATEWAY_MANAGEMENT;
            case "identity" -> Stack.IDENTITY_MANAGEMENT;
            case "inventory" -> Stack.INVENTORY;
            case "order" -> Stack.ORDER;
            case "payment" -> Stack.PAYMENT;
            case "notification" -> Stack.NOTIFICATION;
            case "fake-bank" -> Stack.BANK;
            default -> throw new IllegalArgumentException(part);
        };
        given().baseUri(base).get("/actuator/health").then().statusCode(200).body("status", equalTo("UP"));
    }

    @org.junit.jupiter.api.Test
    void gatewayPublicPortDoesNotExposeActuator() {
        Rest.gatewayAs(Rest.newBuyer()).get("/actuator/health")
                .then().statusCode(404);
    }
}
