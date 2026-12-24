package io.github.felixsimbolon.rebut.e2e.api;

import static io.restassured.RestAssured.given;

import io.restassured.http.ContentType;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * One person using the account API through the gateway, from an address of their own: sign ups and log ins are
 * limited per address, so each test brings its own and keeps to a handful of calls.
 */
final class Identity {

    static final String PASSWORD = "correct-horse-1";

    final String username = "u" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);

    private final String address = "10." + ThreadLocalRandom.current().nextInt(256) + "."
            + ThreadLocalRandom.current().nextInt(256) + "." + ThreadLocalRandom.current().nextInt(256);

    Response signUp() {
        return post("/auth/signup", Map.of("username", username, "password", PASSWORD));
    }

    Response logIn(String password) {
        return post("/auth/login", Map.of("username", username, "password", password));
    }

    Response refresh(String refreshToken) {
        return post("/auth/refresh", Map.of("refreshToken", refreshToken));
    }

    Response logOut(String refreshToken) {
        return post("/auth/logout", Map.of("refreshToken", refreshToken));
    }

    /** A request carrying this token and nothing else that says who it is from. */
    static RequestSpecification bearer(String accessToken) {
        return Rest.gateway().header("Authorization", "Bearer " + accessToken);
    }

    static Response place(String accessToken, UUID categoryId) {
        return bearer(accessToken).header(Rest.KEY, Rest.newKey()).contentType(ContentType.JSON)
                .body("{\"categoryId\":\"" + categoryId + "\",\"quantity\":1}")
                .post("/orders");
    }

    private Response post(String path, Map<String, String> body) {
        return given().spec(Rest.gateway()).header("X-Forwarded-For", address).contentType(ContentType.JSON)
                .body(Rest.json(body)).post(path);
    }
}
