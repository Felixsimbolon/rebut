package io.github.felixsimbolon.rebut.e2e.api;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.startsWith;

import io.github.felixsimbolon.rebut.e2e.Stack;
import io.github.felixsimbolon.rebut.e2e.TestTokens;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Accounts, tokens and what the gateway accepts, against the running identity service. */
@Tag("system")
class IdentityApiTest {

    @Test
    void signingUpGivesTokensAndTheAccountIsWhoTheTokenSays() {
        Identity person = new Identity();

        Response signedUp = person.signUp();
        signedUp.then().statusCode(201).body("account.username", equalTo(person.username))
                .body("account.role", equalTo("USER"));
        String accessToken = signedUp.path("accessToken");

        Identity.bearer(accessToken).get("/auth/me").then().statusCode(200)
                .body("id", equalTo((String) signedUp.path("account.id")));
        Identity.bearer(accessToken).get("/orders").then().statusCode(200).body("size()", equalTo(0));
        person.signUp().then().statusCode(409);
    }

    @Test
    void aWrongPasswordGetsNoTokens() {
        Identity person = new Identity();
        person.signUp().then().statusCode(201);

        person.logIn("not-the-password").then().statusCode(401).body("detail", containsString("Wrong"));
    }

    @Test
    void aRefreshTokenWorksOnceAndUsingItAgainRevokesEverythingThatCameFromIt() {
        Identity person = new Identity();
        String first = person.signUp().then().statusCode(201).extract().path("refreshToken");

        String second = person.refresh(first).then().statusCode(200).extract().path("refreshToken");
        assertThat(second).isNotEqualTo(first);

        person.refresh(first).then().statusCode(401);
        person.refresh(second).then().statusCode(401);
    }

    @Test
    void loggingOutEndsTheRefreshToken() {
        Identity person = new Identity();
        String refreshToken = person.signUp().then().statusCode(201).extract().path("refreshToken");

        person.logOut(refreshToken).then().statusCode(204);

        person.refresh(refreshToken).then().statusCode(401);
    }

    @Test
    void anExpiredOrForgedTokenIsRefused() throws NoSuchAlgorithmException {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        PrivateKey strangers = generator.generateKeyPair().getPrivate();

        for (String token : List.of(TestTokens.expiredFor(Rest.newBuyer()),
                TestTokens.forged(Rest.newBuyer(), strangers), "not-a-token")) {
            Identity.bearer(token).get("/orders").then().statusCode(401)
                    .header("WWW-Authenticate", startsWith("Bearer"));
        }
    }

    @Test
    void theBuyerIdAClientSendsIsIgnored() {
        Rest.Category category = Rest.createCategory(5);
        String victim = Rest.newBuyer();
        UUID theirs = Rest.acceptedOrder(victim, category.categoryId(), 1);
        String mallory = Rest.newBuyer();

        Rest.gatewayAs(mallory).header(Rest.BUYER, victim).get("/orders/{id}", theirs).then().statusCode(404);
        String hers = Identity.bearer(TestTokens.forBuyer(mallory)).header(Rest.BUYER, victim)
                .header(Rest.KEY, Rest.newKey()).contentType("application/json")
                .body("{\"categoryId\":\"" + category.categoryId() + "\",\"quantity\":1}")
                .post("/orders").then().statusCode(202).extract().path("orderId");

        Rest.gatewayAs(victim).get("/orders").then().statusCode(200).body("orderId", not(hasItem(hers)));
        Rest.gatewayAs(mallory).get("/orders").then().statusCode(200).body("orderId", hasItem(hers));
    }

    @Test
    void theTokenMintAndTheKeysAreNotReachableThroughTheGateway() {
        Rest.gateway().contentType("application/json").body("{\"subjects\":[\"rush-1\"]}")
                .post("/internal/tokens").then().statusCode(404);
        Rest.gateway().get("/.well-known/jwks.json").then().statusCode(404);
        Rest.gateway().post("/actuator/signingkeys").then().statusCode(404);
    }

    @Test
    void rotatingTheSigningKeyKeepsOldTokensWorkingAndTheNewKeyIsPickedUp() {
        Identity person = new Identity();
        String before = person.signUp().then().statusCode(201).extract().path("accessToken");
        Identity.bearer(before).get("/orders").then().statusCode(200);

        // Without a content type of its own REST Assured declares a form, which the actuator refuses with 415.
        String active = given().baseUri(Stack.IDENTITY_MANAGEMENT).contentType("application/json")
                .post("/actuator/signingkeys")
                .then().statusCode(200).extract().path("active");

        Response loggedIn = person.logIn(Identity.PASSWORD);
        String after = loggedIn.then().statusCode(200).extract().path("accessToken");
        assertThat(header(after)).contains(active);
        assertThat(header(before)).doesNotContain(active);

        // The gateway asks for keys at most once every few seconds, so the new one can take that long.
        await().atMost(Duration.ofSeconds(15)).pollInterval(Duration.ofSeconds(1)).untilAsserted(
                () -> Identity.bearer(after).get("/orders").then().statusCode(200));
        Identity.bearer(before).get("/orders").then().statusCode(200);
    }

    @Test
    void aRevokedSigningKeyIsRefusedAtOnceAndANewLoginWorks() {
        Identity person = new Identity();
        String before = person.signUp().then().statusCode(201).extract().path("accessToken");
        Identity.bearer(before).get("/orders").then().statusCode(200);
        String kid = JsonPath.from(header(before)).getString("kid");

        given().baseUri(Stack.IDENTITY_MANAGEMENT).delete("/actuator/signingkeys/{kid}", kid).then().statusCode(200);
        given().baseUri(Stack.GATEWAY_MANAGEMENT).contentType("application/json").post("/actuator/issuerkeys")
                .then().statusCode(200);

        Identity.bearer(before).get("/orders").then().statusCode(401);
        String after = person.logIn(Identity.PASSWORD).then().statusCode(200).extract().path("accessToken");
        Identity.bearer(after).get("/orders").then().statusCode(200);
    }

    private static String header(String token) {
        return new String(Base64.getUrlDecoder().decode(token.substring(0, token.indexOf('.'))));
    }
}
