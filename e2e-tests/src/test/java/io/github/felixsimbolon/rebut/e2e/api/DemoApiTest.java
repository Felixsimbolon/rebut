package io.github.felixsimbolon.rebut.e2e.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.github.felixsimbolon.rebut.e2e.Stack;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The demo's own login as the pages use it: a session cookie plus a CSRF token, with the account and its tokens in the
 * identity service behind it, then the store calls made as that account. Skipped with a message when the stack was
 * started without the demo profile.
 *
 * Wrong-password logins are kept to a few per run on purpose. Identity counts failures per client address (20 in ten
 * minutes) and a locked address cannot log in at all, so a lock-out test would break the tests after it.
 */
@Tag("system")
class DemoApiTest {

    private static final String PASSWORD = "correct-horse-1";

    @BeforeAll
    static void demoIsUp() {
        boolean up;
        try {
            up = RestAssured.given().baseUri(Stack.DEMO).get("/actuator/health").statusCode() == 200;
        } catch (RuntimeException e) {
            up = false;
        }
        assumeTrue(up, "The demo service at " + Stack.DEMO + " is not reachable; start the stack with --profile demo or set rebut.demoUrl");
    }

    private static String newName() {
        return "u" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    private static Response signUp(DemoSession session, String username, String password, String email) {
        Map<String, String> fields = new java.util.LinkedHashMap<>();
        if (username != null) {
            fields.put("username", username);
        }
        if (password != null) {
            fields.put("password", password);
        }
        if (email != null) {
            fields.put("email", email);
        }
        return session.post("/api/signup", Rest.json(fields));
    }

    private static DemoSession loggedInUser() {
        DemoSession session = new DemoSession();
        signUp(session, newName(), PASSWORD, null).then().statusCode(201);
        return session;
    }

    private static DemoSession loggedInAdmin() {
        DemoSession session = new DemoSession();
        String user = System.getProperty("rebut.demoAdminUsername", "admin");
        String password = System.getProperty("rebut.demoAdminPassword", "admin-local-pw");
        Response login = session.post("/api/login", Rest.json(Map.of("username", user, "password", password)));
        assumeTrue(login.statusCode() == 200, "The admin account could not log in (status " + login.statusCode()
                + "); set rebut.demoAdminUsername and rebut.demoAdminPassword");
        return session;
    }

    @Test
    void healthIsUp() {
        Rest.demo().get("/actuator/health").then().statusCode(200).body("status", equalTo("UP"));
    }

    @Test
    void meWithoutLoginAnswers200AsNotAuthenticated() {
        Rest.demo().get("/api/me").then().statusCode(200).body("authenticated", equalTo(false));
    }

    @Test
    void firstReadIssuesTheCsrfCookie() {
        DemoSession session = new DemoSession();

        assertThat(session.csrfToken()).isNotBlank();
    }

    @Test
    void signUpLogsTheNewAccountInAsAUser() {
        DemoSession session = new DemoSession();
        String name = newName();

        signUp(session, name, PASSWORD, "me@example.com").then().statusCode(201)
                .body("authenticated", equalTo(true)).body("username", equalTo(name))
                .body("role", equalTo("USER")).body("email", equalTo("me@example.com"));

        session.get("/api/me").then().statusCode(200).body("username", equalTo(name));
    }

    @Test
    void loginWithTheRightPasswordStartsASession() {
        DemoSession signup = new DemoSession();
        String name = newName();
        signUp(signup, name, PASSWORD, null).then().statusCode(201);

        DemoSession fresh = new DemoSession();
        fresh.post("/api/login", Rest.json(Map.of("username", name, "password", PASSWORD))).then().statusCode(200)
                .body("username", equalTo(name));
        fresh.get("/api/me").then().body("authenticated", equalTo(true));
    }

    @Test
    void loginWithAWrongPasswordIs401WithTheSameMessageAsAnUnknownUser() {
        DemoSession session = new DemoSession();
        String name = newName();
        signUp(session, name, PASSWORD, null).then().statusCode(201);

        DemoSession fresh = new DemoSession();
        String wrongPassword = fresh.post("/api/login", Rest.json(Map.of("username", name, "password", "not-the-password")))
                .then().statusCode(401).extract().path("message");
        String unknownUser = fresh.post("/api/login", Rest.json(Map.of("username", newName(), "password", PASSWORD)))
                .then().statusCode(401).extract().path("message");

        assertThat(wrongPassword).isEqualTo("Wrong username or password.").isEqualTo(unknownUser);
        fresh.get("/api/me").then().body("authenticated", equalTo(false));
    }

    @Test
    void loginWithAnEmptyPasswordIs401() {
        new DemoSession().post("/api/login", Rest.json(Map.of("username", newName(), "password", ""))).then().statusCode(401);
    }

    @Test
    void logoutEndsTheSession() {
        DemoSession session = loggedInUser();

        session.postEmpty("/api/logout").then().statusCode(204);

        session.get("/api/me").then().body("authenticated", equalTo(false));
        session.get("/api/store/orders").then().statusCode(401);
    }

    @ParameterizedTest(name = "username of {0} characters is accepted")
    @ValueSource(ints = {3, 32})
    void usernameLengthAtTheLimitsIsAccepted(int length) {
        // A 3 character name can collide with an earlier run's account, so another name of the same length is tried.
        int status = 0;
        for (int attempt = 0; attempt < 20 && status != 201; attempt++) {
            String name = ("u" + UUID.randomUUID().toString().replace("-", "") + "0".repeat(length)).substring(0, length);
            status = signUp(new DemoSession(), name, PASSWORD, null).statusCode();
            assertThat(status).isIn(201, 409);
        }
        assertThat(status).isEqualTo(201);
    }

    @ParameterizedTest(name = "username of {0} characters is refused")
    @ValueSource(ints = {0, 1, 2, 33})
    void usernameLengthOutsideTheLimitsIsRefused(int length) {
        signUp(new DemoSession(), "a".repeat(length), PASSWORD, null).then().statusCode(400)
                .body("message", containsString("3 to 32"));
    }

    @ParameterizedTest(name = "username [{0}] is refused")
    @ValueSource(strings = {"has space", "bad/char", "bad@char", "bad+char", "caféname"})
    void usernameWithOtherCharactersIsRefused(String username) {
        signUp(new DemoSession(), username, PASSWORD, null).then().statusCode(400);
    }

    @Test
    void usernameIsLowerCasedAndTrimmed() {
        String name = newName();

        signUp(new DemoSession(), "  " + name.toUpperCase() + "  ", PASSWORD, null).then().statusCode(201)
                .body("username", equalTo(name));
        signUp(new DemoSession(), name, PASSWORD, null).then().statusCode(409);
    }

    @Test
    void takenUsernameConflicts() {
        String name = newName();
        signUp(new DemoSession(), name, PASSWORD, null).then().statusCode(201);

        signUp(new DemoSession(), name, PASSWORD, null).then().statusCode(409).body("message", containsString("taken"));
    }

    @Test
    void passwordOfEightCharactersIsAcceptedAndSevenIsRefused() {
        signUp(new DemoSession(), newName(), "12345678", null).then().statusCode(201);
        signUp(new DemoSession(), newName(), "1234567", null).then().statusCode(400)
                .body("message", containsString("at least 8"));
    }

    @Test
    void passwordOf72BytesIsAcceptedAnd73IsRefused() {
        signUp(new DemoSession(), newName(), "p".repeat(72), null).then().statusCode(201);
        signUp(new DemoSession(), newName(), "p".repeat(73), null).then().statusCode(400)
                .body("message", containsString("72 bytes"));
    }

    @Test
    void passwordLimitCountsBytesNotCharacters() {
        // 36 two-byte characters are 72 bytes; 37 are 74.
        signUp(new DemoSession(), newName(), "é".repeat(36), null).then().statusCode(201);
        signUp(new DemoSession(), newName(), "é".repeat(37), null).then().statusCode(400);
    }

    @Test
    void emailIsOptionalButMustLookLikeAnAddress() {
        signUp(new DemoSession(), newName(), PASSWORD, null).then().statusCode(201);
        signUp(new DemoSession(), newName(), PASSWORD, "").then().statusCode(201);
        signUp(new DemoSession(), newName(), PASSWORD, "nobody").then().statusCode(400);
        signUp(new DemoSession(), newName(), PASSWORD, "a b@example.com").then().statusCode(400);
        signUp(new DemoSession(), newName(), PASSWORD, "a".repeat(250) + "@x.io").then().statusCode(400);
    }

    @Test
    void signUpWithMissingFieldsIsRefused() {
        signUp(new DemoSession(), null, PASSWORD, null).then().statusCode(400);
        signUp(new DemoSession(), newName(), null, null).then().statusCode(400);
        new DemoSession().post("/api/signup", "{}").then().statusCode(400);
    }

    @Test
    void signUpWithMalformedJsonIsRefused() {
        new DemoSession().post("/api/signup", "{\"username\":").then().statusCode(400);
    }

    @Test
    void aWriteWithoutTheCsrfHeaderIsRefusedWith403() {
        DemoSession session = new DemoSession();

        session.requestWithoutCsrfHeader().contentType(ContentType.JSON)
                .body(Rest.json(Map.of("username", newName(), "password", PASSWORD)))
                .post("/api/signup").then().statusCode(403).body("message", containsString("security token"));
    }

    @Test
    void aWriteWithAWrongCsrfHeaderIsRefusedWith403() {
        DemoSession session = new DemoSession();

        session.requestWithoutCsrfHeader().header("X-XSRF-TOKEN", "not-the-token").contentType(ContentType.JSON)
                .body(Rest.json(Map.of("username", newName(), "password", PASSWORD)))
                .post("/api/signup").then().statusCode(403);
    }

    @Test
    void loginWithoutTheCsrfHeaderIsRefusedWith403() {
        Rest.demo().contentType(ContentType.JSON).body(Rest.json(Map.of("username", "admin", "password", "x")))
                .post("/api/login").then().statusCode(403);
    }

    @Test
    void adminEndpointsAnswer401WithoutLogin() {
        Rest.demo().get("/api/admin/events").then().statusCode(401).body("message", containsString("Log in"));
        Rest.demo().get("/api/admin/events/{id}/summary", UUID.randomUUID()).then().statusCode(401);
    }

    @Test
    void adminWritesWithoutLoginButWithCsrfAnswer401() {
        DemoSession anonymous = new DemoSession();

        anonymous.post("/api/admin/events", "{\"name\":\"nope\"}").then().statusCode(401);
    }

    @Test
    void adminEndpointsAnswer403ForAnOrdinaryAccount() {
        DemoSession user = loggedInUser();

        user.get("/api/admin/events").then().statusCode(403).body("message", containsString("admin"));
        user.post("/api/admin/events", "{\"name\":\"nope\"}").then().statusCode(403);
    }

    @Test
    void adminCanListAndCreateEvents() {
        DemoSession admin = loggedInAdmin();
        admin.get("/api/me").then().body("role", equalTo("ADMIN"));
        String name = "admin-" + UUID.randomUUID();

        String id = admin.post("/api/admin/events", "{\"name\":\"" + name + "\"}").then().statusCode(201).extract().path("id");

        admin.get("/api/admin/events").then().statusCode(200);
        admin.get("/api/admin/events/{id}/summary", id).then().statusCode(200);
    }

    @Test
    void storeOrdersNeedALogin() {
        Rest.demo().get("/api/store/orders").then().statusCode(401);
        Rest.demo().get("/api/store/orders/{id}", UUID.randomUUID()).then().statusCode(401);
    }

    @Test
    void storeWritesNeedALoginEvenWithACsrfToken() {
        DemoSession anonymous = new DemoSession();
        UUID event = UUID.randomUUID();

        anonymous.post("/api/store/events/{id}/orders", "{\"categoryId\":\"" + UUID.randomUUID()
                + "\",\"quantity\":1,\"idempotencyKey\":\"k\"}", event).then().statusCode(401);
        anonymous.post("/api/store/orders/{id}/pay", "{\"card\":\"ok\"}", UUID.randomUUID()).then().statusCode(401);
        anonymous.postEmpty("/api/store/orders/{id}/cancel", UUID.randomUUID()).then().statusCode(401);
    }

    @Test
    void anAnonymousVisitorCanReadEventsWithAVisitorIdAndNotWithout() {
        Rest.demo().header("X-Visitor-Id", "visitor-" + UUID.randomUUID()).get("/api/store/events")
                .then().statusCode(200);
        Rest.demo().get("/api/store/events").then().statusCode(400).body("detail", containsString("X-Visitor-Id"));
        Rest.demo().header("X-Visitor-Id", "short").get("/api/store/events").then().statusCode(400);
    }

    @Test
    void anAccountBuysAndPaysThroughTheStoreAndAnotherAccountCannotTouchTheOrder() {
        Rest.Category category = Rest.createCategory(20);
        DemoSession alice = loggedInUser();
        DemoSession bob = loggedInUser();

        String orderId = alice.post("/api/store/events/{id}/orders", placeBody(category, 2, UUID.randomUUID().toString()),
                category.eventId()).then().statusCode(202).extract().path("orderId");
        awaitHeld(alice, orderId);

        bob.get("/api/store/orders/{id}", orderId).then().statusCode(404);
        bob.postEmpty("/api/store/orders/{id}/cancel", orderId).then().statusCode(404);
        bob.post("/api/store/orders/{id}/pay", "{\"card\":\"ok\"}", orderId).then().statusCode(404);
        bob.get("/api/store/orders").then().statusCode(200).body("orderId", not(hasItem(orderId)));
        alice.get("/api/store/orders").then().statusCode(200).body("orderId", hasItem(orderId));

        alice.post("/api/store/orders/{id}/pay", "{\"card\":\"ok\"}", orderId).then().statusCode(202);
        alice.post("/api/store/orders/{id}/pay", "{\"card\":\"ok\"}", orderId).then().statusCode(409)
                .body("detail", containsString("already paid"));
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(45)).pollInterval(java.time.Duration.ofMillis(500))
                .untilAsserted(() -> assertThat((String) alice.get("/api/store/orders/{id}", orderId).path("status"))
                        .isEqualTo("CONFIRMED"));
        alice.postEmpty("/api/store/orders/{id}/cancel", orderId).then().statusCode(409);
    }

    @Test
    void anAccountCanCancelItsOwnHeldOrder() {
        Rest.Category category = Rest.createCategory(20);
        DemoSession alice = loggedInUser();
        String orderId = alice.post("/api/store/events/{id}/orders", placeBody(category, 1, UUID.randomUUID().toString()),
                category.eventId()).then().statusCode(202).extract().path("orderId");
        awaitHeld(alice, orderId);

        alice.postEmpty("/api/store/orders/{id}/cancel", orderId).then().statusCode(200).body("status", equalTo("CANCELLED"));
        alice.post("/api/store/orders/{id}/pay", "{\"card\":\"ok\"}", orderId).then().statusCode(409);
    }

    @ParameterizedTest(name = "store order with quantity {0} is refused")
    @CsvSource({"0", "-1"})
    void storeOrderQuantityBelowOneIsRefused(int quantity) {
        Rest.Category category = Rest.createCategory(20);
        DemoSession alice = loggedInUser();

        alice.post("/api/store/events/{id}/orders", placeBody(category, quantity, UUID.randomUUID().toString()),
                category.eventId()).then().statusCode(400);
    }

    @Test
    void storeOrderQuantityAboveTheMaximumIsRefusedAndTheMaximumIsAccepted() {
        Rest.Category category = Rest.createCategory(50);
        DemoSession alice = loggedInUser();
        int max = Rest.maxTicketsPerOrder();

        alice.post("/api/store/events/{id}/orders", placeBody(category, max + 1, UUID.randomUUID().toString()),
                category.eventId()).then().statusCode(400);
        alice.post("/api/store/events/{id}/orders", placeBody(category, max, UUID.randomUUID().toString()),
                category.eventId()).then().statusCode(202);
    }

    @Test
    void storeOrderNeedsAnIdempotencyKeyOfAtMost128Characters() {
        Rest.Category category = Rest.createCategory(20);
        DemoSession alice = loggedInUser();

        alice.post("/api/store/events/{id}/orders", "{\"categoryId\":\"" + category.categoryId() + "\",\"quantity\":1}",
                category.eventId()).then().statusCode(400);
        alice.post("/api/store/events/{id}/orders", placeBody(category, 1, "k".repeat(129)), category.eventId())
                .then().statusCode(400);
        alice.post("/api/store/events/{id}/orders", placeBody(category, 1, "k".repeat(128)), category.eventId())
                .then().statusCode(202);
    }

    @Test
    void storePayWithACardNameTheDemoDoesNotKnowIsRefused() {
        Rest.Category category = Rest.createCategory(20);
        DemoSession alice = loggedInUser();
        String orderId = alice.post("/api/store/events/{id}/orders", placeBody(category, 1, UUID.randomUUID().toString()),
                category.eventId()).then().statusCode(202).extract().path("orderId");
        awaitHeld(alice, orderId);

        alice.post("/api/store/orders/{id}/pay", "{\"card\":\"visa\"}", orderId).then().statusCode(400);
        alice.post("/api/store/orders/{id}/pay", "{}", orderId).then().statusCode(400);
    }

    @Test
    void storeUnknownOrderAndUnknownEventAreNotFound() {
        DemoSession alice = loggedInUser();

        alice.get("/api/store/orders/{id}", UUID.randomUUID()).then().statusCode(404);
        alice.get("/api/store/events/{id}", UUID.randomUUID()).then().statusCode(404);
    }

    @Test
    void rebutPayRefusesACardNameItDoesNotKnow() {
        Rest.Held held = Rest.heldOrder(1);

        new DemoSession().request().contentType(ContentType.JSON).body("{\"card\":\"tok_ok\"}")
                .post("/api/pay/{code}", held.paymentCode()).then().statusCode(400);
    }

    @Test
    void rebutPayShowsAndPaysACodeWithoutALogin() {
        Rest.Held held = Rest.heldOrder(1);

        Rest.demo().get("/api/pay/{code}", held.paymentCode()).then().statusCode(200)
                .body("payable", equalTo(true)).body("orderId", notNullValue());
        Rest.demo().get("/api/pay/{code}", "0000000000000000").then().statusCode(404);

        DemoSession anonymous = new DemoSession();
        anonymous.request().contentType(ContentType.JSON).header("Idempotency-Key", Rest.newKey())
                .body("{\"card\":\"ok\"}").post("/api/pay/{code}", held.paymentCode()).then().statusCode(202);
        Rest.awaitStatus(held.buyer(), held.orderId(), "CONFIRMED");
    }

    private static String placeBody(Rest.Category category, int quantity, String key) {
        return "{\"categoryId\":\"" + category.categoryId() + "\",\"quantity\":" + quantity + ",\"idempotencyKey\":\""
                + key + "\"}";
    }

    private static void awaitHeld(DemoSession session, String orderId) {
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(45)).pollInterval(java.time.Duration.ofMillis(500))
                .untilAsserted(() -> assertThat((String) session.get("/api/store/orders/{id}", orderId).path("status"))
                        .isEqualTo("HELD"));
    }
}
