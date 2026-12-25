package io.github.felixsimbolon.rebut.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Who the gateway believes a request is from. Needs no Docker: Redis points at a closed port, so the limiter lets
 * everything through, and the services are stubs.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "gateway.auth.jwks-min-refetch-interval=1s",
        // Once the limiter has given up on Redis, keep it that way, so no later request waits for the closed port.
        "gateway.rate-limit.redis-retry-interval=1h"})
class AuthRoutingTests {

    private static final String JWKS_PATH = "/.well-known/jwks.json";
    private static final StubUpstream ORDER = new StubUpstream("order", false);
    private static final StubUpstream INVENTORY = new StubUpstream("inventory", false);
    private static final StubUpstream IDENTITY = new StubUpstream("identity", false);

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws IOException {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        registry.add("gateway.order-url", ORDER::url);
        registry.add("gateway.inventory-url", INVENTORY::url);
        registry.add("gateway.identity-url", IDENTITY::url);
        registry.add("gateway.auth.jwks-url", () -> IDENTITY.url() + JWKS_PATH);
        registry.add("spring.data.redis.host", () -> "localhost");
        registry.add("spring.data.redis.port", () -> closedPort);
    }

    @AfterAll
    static void stopStubs() {
        ORDER.close();
        INVENTORY.close();
        IDENTITY.close();
    }

    @Value("${local.server.port}")
    int port;

    @Value("${local.management.port}")
    int managementPort;

    Http http;

    @BeforeEach
    void setUp() {
        http = Http.verbatim(port);
        ORDER.reset();
        INVENTORY.reset();
        IDENTITY.reset();
    }

    @Test
    void aBuyerRouteWithoutATokenIsUnauthorizedAndNothingIsForwarded() {
        String eventId = "0b7f7c1e-7f55-4f9e-9a57-2f4f6d1f0a11";

        List<HttpResponse<String>> refused = List.of(
                http.get("/orders"),
                http.get("/orders/abc", "X-Buyer-Id", "mallory"),
                http.post("/orders", "{}", "Content-Type", "application/json"),
                http.post("/orders/abc/pay", "{}", "Authorization", "Basic bWFsbG9yeTp4"),
                http.post("/events/" + eventId + "/queue", ""),
                http.get("/events/" + eventId + "/queue/me", "X-Buyer-Id", "mallory"));

        assertThat(refused).allSatisfy(response -> {
            assertThat(response.statusCode()).isEqualTo(401);
            assertThat(response.headers().firstValue("WWW-Authenticate")).contains("Bearer");
            assertThat(response.headers().firstValue("Content-Type").orElseThrow())
                    .startsWith("application/problem+json");
        });
        assertThat(ORDER.received()).isEmpty();
        assertThat(INVENTORY.received()).isEmpty();
    }

    @Test
    void theBuyerIdIsTheTokensSubjectWhateverTheClientSends() {
        HttpResponse<String> response = http.get("/orders/abc",
                "Authorization", "Bearer " + TestTokens.forBuyer("user-1"),
                "X-Buyer-Id", "user-2", "x-buyer-id", "user-3", "X-Client-Address", "198.51.100.9");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(ORDER.received()).singleElement().satisfies(request -> {
            assertThat(request.headers()).containsEntry("X-Buyer-Id", "user-1")
                    .containsEntry("X-Client-Address", "127.0.0.1")
                    .doesNotContainKey("Authorization");
        });
    }

    @Test
    void aTokenIdentityWouldNotHaveSignedLikeThisIsRefused() throws JOSEException {
        RSAKey stranger = new RSAKeyGenerator(2048).keyID(TestTokens.KEY_ID).generate();
        JWTClaimsSet good = TestTokens.claims("user-1").build();

        List<String> tokens = List.of(
                "not-a-token",
                TestTokens.sign(good, TestTokens.KEY_ID, stranger.toRSAPrivateKey()),
                testSigned(TestTokens.claims("user-1").expirationTime(Date.from(Instant.now().minusSeconds(60)))),
                testSigned(TestTokens.claims("user-1").expirationTime(null)),
                testSigned(TestTokens.claims("user-1").notBeforeTime(Date.from(Instant.now().plusSeconds(600)))),
                testSigned(TestTokens.claims("user-1").issuer("someone-else")),
                testSigned(TestTokens.claims("user-1").audience("another-api")),
                testSigned(TestTokens.claims(null)),
                testSigned(TestTokens.claims("two words")),
                TestTokens.sign(good, new JWSHeader.Builder(JWSAlgorithm.HS256).keyID(TestTokens.KEY_ID).build(),
                        new MACSigner("x".repeat(32))),
                TestTokens.forBuyer("user-1").substring(0, TestTokens.forBuyer("user-1").lastIndexOf('.') + 1));

        assertThat(tokens).allSatisfy(token -> {
            HttpResponse<String> response = http.get("/orders", "Authorization", "Bearer " + token);
            assertThat(response.statusCode()).isEqualTo(401);
            assertThat(response.headers().firstValue("WWW-Authenticate")).contains("Bearer error=\"invalid_token\"");
        });
        assertThat(ORDER.received()).isEmpty();
    }

    @Test
    void identitysKeysAreFetchedAndAKeyItAddsLaterIsPickedUp() throws JOSEException {
        RSAKey first = identityKey("first");
        serve(first);
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> assertThat(ordersAs(first)).isEqualTo(200));

        RSAKey second = identityKey("second");
        serve(second, first);

        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> assertThat(ordersAs(second)).isEqualTo(200));
        assertThat(ordersAs(first)).isEqualTo(200);
    }

    @Test
    void anUnknownKeyWhileIdentityCannotBeAskedIsUnavailableRatherThanRefused() throws JOSEException {
        RSAKey key = identityKey("while-down");
        IDENTITY.respondTo(JWKS_PATH, 500, "{}");

        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            HttpResponse<String> response = http.get("/orders", "Authorization", bearer(key));
            assertThat(response.statusCode()).isEqualTo(503);
            assertThat(response.headers().firstValue("Retry-After")).contains("1");
        });
        // Keys already known keep working.
        assertThat(http.get("/orders", "Authorization", "Bearer " + TestTokens.forBuyer("user-1")).statusCode())
                .isEqualTo(200);
    }

    @Test
    void theManagementPortCanDropARevokedKeyAtOnceAndThePublicPortCannot() throws JOSEException {
        RSAKey leaked = identityKey("leaked");
        serve(leaked);
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> assertThat(ordersAs(leaked)).isEqualTo(200));
        serve(identityKey("replacement"));
        assertThat(ordersAs(leaked)).isEqualTo(200);

        assertThat(http.post("/actuator/issuerkeys", "").statusCode()).isEqualTo(404);
        HttpResponse<String> reloaded = Http.verbatim(managementPort).post("/actuator/issuerkeys", "");

        assertThat(reloaded.statusCode()).as(reloaded.body()).isEqualTo(200);
        assertThat(reloaded.body()).contains("replacement").doesNotContain("leaked");
        assertThat(ordersAs(leaked)).isEqualTo(401);
    }

    @Test
    void ticketAndResaleRoutesNeedATokenAndGoToOrderWithTheBuyer() {
        String id = "0b7f7c1e-7f55-4f9e-9a57-2f4f6d1f0a11";
        List<HttpResponse<String>> refused = List.of(
                http.get("/tickets", "X-Buyer-Id", "mallory"),
                http.post("/tickets/claim", "{}", "Content-Type", "application/json"),
                http.post("/tickets/" + id + "/transfer", ""),
                http.post("/tickets/" + id + "/listing/cancel", ""),
                http.post("/listings/" + id + "/reserve", ""),
                http.get("/resales/" + id),
                http.post("/resales/" + id + "/pay", "{}"));
        assertThat(refused).extracting(HttpResponse::statusCode).containsOnly(401);
        assertThat(ORDER.received()).isEmpty();

        String token = "Bearer " + TestTokens.forBuyer("user-1");
        assertThat(http.get("/tickets", "Authorization", token).statusCode()).isEqualTo(200);
        assertThat(http.post("/listings/" + id + "/reserve", "", "Authorization", token).statusCode()).isEqualTo(200);

        assertThat(ORDER.received()).hasSize(2).allSatisfy(request -> assertThat(request.headers())
                .containsEntry("X-Buyer-Id", "user-1"));
    }

    @Test
    void anEventsListingsArePublicAndServedByOrderNotInventory() {
        assertThat(http.get("/events/0b7f7c1e-7f55-4f9e-9a57-2f4f6d1f0a11/listings", "X-Buyer-Id", "mallory")
                .statusCode()).isEqualTo(200);

        assertThat(ORDER.received()).singleElement().satisfies(request -> assertThat(request.headers())
                .doesNotContainKey("X-Buyer-Id"));
        assertThat(INVENTORY.received()).isEmpty();
    }

    @Test
    void publicRoutesNeedNoTokenAndCarryTheClientsAddress() {
        assertThat(http.get("/events", "X-Buyer-Id", "mallory", "X-Forwarded-For", "203.0.113.7").statusCode())
                .isEqualTo(200);
        assertThat(http.get("/payments/1234567890123456").statusCode()).isEqualTo(200);

        assertThat(INVENTORY.received()).singleElement().satisfies(request -> assertThat(request.headers())
                .containsEntry("X-Client-Address", "203.0.113.7")
                .doesNotContainKey("X-Buyer-Id"));
        assertThat(ORDER.received()).hasSize(1);
    }

    @Test
    void theSeatMapIsAPublicReadOfInventory() {
        String path = "/events/0b7f7c1e-7f55-4f9e-9a57-2f4f6d1f0a11/categories/0b7f7c1e-7f55-4f9e-9a57-2f4f6d1f0a22/seats";

        assertThat(http.get(path, "X-Forwarded-For", "203.0.113.8").statusCode()).isEqualTo(200);

        assertThat(INVENTORY.received()).singleElement().satisfies(request -> {
            assertThat(request.path()).isEqualTo(path);
            assertThat(request.headers()).containsEntry("X-Client-Address", "203.0.113.8");
        });
    }

    @Test
    void theAccountCallsReachIdentityAndItsOtherPathsDoNot() {
        assertThat(http.post("/auth/signup", "{\"a\":1}", "Content-Type", "application/json").statusCode())
                .isEqualTo(200);
        http.post("/auth/login", "{}", "Content-Type", "application/json");
        http.post("/auth/refresh", "{}", "Content-Type", "application/json");
        http.post("/auth/logout", "{}", "Content-Type", "application/json");
        http.get("/auth/me", "Authorization", "Bearer some-token");

        assertThat(IDENTITY.received()).extracting(StubUpstream.Received::path)
                .containsExactly("/auth/signup", "/auth/login", "/auth/refresh", "/auth/logout", "/auth/me");
        assertThat(IDENTITY.received().getFirst().body()).isEqualTo("{\"a\":1}");
        assertThat(IDENTITY.received().getLast().headers()).containsEntry("Authorization", "Bearer some-token");

        IDENTITY.reset();
        assertThat(http.post("/internal/tokens", "{\"subjects\":[\"rush-1\"]}", "Content-Type", "application/json")
                .statusCode()).isEqualTo(404);
        assertThat(http.get(JWKS_PATH).statusCode()).isEqualTo(404);
        assertThat(IDENTITY.received()).isEmpty();
    }

    private int ordersAs(RSAKey key) throws JOSEException {
        return http.get("/orders", "Authorization", bearer(key)).statusCode();
    }

    private static String bearer(RSAKey key) throws JOSEException {
        return "Bearer " + TestTokens.sign(TestTokens.claims("user-9").build(), key.getKeyID(), key.toRSAPrivateKey());
    }

    private static String testSigned(JWTClaimsSet.Builder claims) {
        return TestTokens.forClaims(claims.build());
    }

    private static RSAKey identityKey(String id) throws JOSEException {
        return new RSAKeyGenerator(2048).keyUse(KeyUse.SIGNATURE).keyID(id).generate();
    }

    private static void serve(RSAKey... keys) {
        IDENTITY.respondTo(JWKS_PATH, 200, new JWKSet(List.of(keys)).toPublicJWKSet().toString());
    }
}
