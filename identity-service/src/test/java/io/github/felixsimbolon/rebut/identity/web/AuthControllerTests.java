package io.github.felixsimbolon.rebut.identity.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.felixsimbolon.rebut.identity.IdentityProperties;
import io.github.felixsimbolon.rebut.identity.MovingClock;
import io.github.felixsimbolon.rebut.identity.TestSettings;
import io.github.felixsimbolon.rebut.identity.account.AccountService;
import io.github.felixsimbolon.rebut.identity.account.LoginLimiter;
import io.github.felixsimbolon.rebut.identity.account.SignUpLimiter;
import io.github.felixsimbolon.rebut.identity.account.TestAttemptLog;
import io.github.felixsimbolon.rebut.identity.account.TestAccounts;
import io.github.felixsimbolon.rebut.identity.session.RefreshTokens;
import io.github.felixsimbolon.rebut.identity.session.TestRefreshTokens;
import io.github.felixsimbolon.rebut.identity.token.KeyCipher;
import io.github.felixsimbolon.rebut.identity.token.KeyRing;
import io.github.felixsimbolon.rebut.identity.token.TestSigningKeys;
import io.github.felixsimbolon.rebut.identity.token.TokenIssuer;
import io.github.felixsimbolon.rebut.identity.token.TokenReader;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The controllers over in-memory stores, so the HTTP contract is checked without a database. */
class AuthControllerTests {

    private final MovingClock clock = new MovingClock();
    private final IdentityProperties settings = TestSettings.defaults();
    private final TestAccounts accounts = new TestAccounts();
    private final KeyRing keys = new KeyRing(new TestSigningKeys(), new KeyCipher(settings), settings, clock);
    private final TokenIssuer issuer = new TokenIssuer(keys, settings, clock);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(
            new AuthController(new AccountService(accounts, new BCryptPasswordEncoder(4), clock), new LoginLimiter(clock, new TestAttemptLog()),
                    new SignUpLimiter(clock, 3, Duration.ofMinutes(10), new TestAttemptLog()), issuer, new TokenReader(keys, settings, clock),
                    new RefreshTokens(new TestRefreshTokens(), settings, clock), clock),
            new JwksController(keys), new InternalTokenController(issuer, settings)).build();
    private final JsonMapper json = JsonMapper.builder().build();

    private ResultActions send(String path, String body, String... headers) throws Exception {
        var request = post(path).contentType(MediaType.APPLICATION_JSON).content(body);
        for (int i = 0; i + 1 < headers.length; i += 2) {
            request.header(headers[i], headers[i + 1]);
        }
        return mvc.perform(request);
    }

    private static String credentials(String username, String password) {
        return "{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}";
    }

    private static String refresh(String token) {
        return "{\"refreshToken\":\"" + token + "\"}";
    }

    private JsonNode body(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString());
    }

    private JsonNode signUp(String username) throws Exception {
        return body(send("/auth/signup", credentials(username, "long enough")).andExpect(status().isCreated()));
    }

    @Test
    void signUpAnswersWithBothTokensAndTheAccount() throws Exception {
        send("/auth/signup", "{\"username\":\"Alice\",\"password\":\"long enough\",\"email\":\"a@example.com\"}")
                .andExpect(status().isCreated())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.expiresIn").value(900))
                .andExpect(jsonPath("$.expiresAt").isNotEmpty())
                .andExpect(jsonPath("$.refreshToken").isNotEmpty())
                .andExpect(jsonPath("$.account.id").isNotEmpty())
                .andExpect(jsonPath("$.account.username").value("alice"))
                .andExpect(jsonPath("$.account.role").value("USER"))
                .andExpect(jsonPath("$.account.email").value("a@example.com"));
        assertThat(accounts.byName.get("alice").passwordHash()).startsWith("$2");
    }

    @Test
    void aBadSignUpIs400ATakenNameIs409AndTooManyFromOneAddressAre429() throws Exception {
        send("/auth/signup", credentials("al", "long enough")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("3 to 32")));
        send("/auth/signup", "{}").andExpect(status().isBadRequest());

        send("/auth/signup", credentials("first", "long enough"), "X-Client-Address", "192.0.2.1").andExpect(status().isCreated());
        send("/auth/signup", credentials("FIRST", "long enough"), "X-Client-Address", "192.0.2.1").andExpect(status().isConflict());
        send("/auth/signup", credentials("second", "long enough"), "X-Client-Address", "192.0.2.1").andExpect(status().isCreated());
        send("/auth/signup", credentials("third", "long enough"), "X-Client-Address", "192.0.2.1")
                .andExpect(status().isTooManyRequests()).andExpect(header().exists("Retry-After"));
        send("/auth/signup", credentials("third", "long enough"), "X-Client-Address", "192.0.2.2").andExpect(status().isCreated());
    }

    @Test
    void aWrongPasswordAndAnUnknownNameGetTheSameAnswerAndFiveOfThemLockTheName() throws Exception {
        signUp("carol");
        String wrong = send("/auth/login", credentials("carol", "not the one")).andExpect(status().isUnauthorized())
                .andReturn().getResponse().getContentAsString();
        String unknown = send("/auth/login", credentials("nobody", "not the one")).andExpect(status().isUnauthorized())
                .andReturn().getResponse().getContentAsString();
        assertThat(wrong).isEqualTo(unknown).contains("Wrong username or password");

        for (int i = 1; i < LoginLimiter.MAX_FAILS_PER_USERNAME; i++) {
            send("/auth/login", credentials("carol", "wrong " + i)).andExpect(status().isUnauthorized());
        }
        send("/auth/login", credentials("carol", "long enough"))
                .andExpect(status().isTooManyRequests()).andExpect(header().exists("Retry-After"));
    }

    @Test
    void refreshRotatesAndAReusedTokenEndsTheLogin() throws Exception {
        signUp("dan");
        String first = body(send("/auth/login", credentials("dan", "long enough")).andExpect(status().isOk()))
                .path("refreshToken").asString();

        String second = body(send("/auth/refresh", refresh(first)).andExpect(status().isOk())
                .andExpect(jsonPath("$.account.username").value("dan"))).path("refreshToken").asString();
        assertThat(second).isNotEqualTo(first);

        send("/auth/refresh", refresh(first)).andExpect(status().isUnauthorized());
        send("/auth/refresh", refresh(second)).andExpect(status().isUnauthorized());
        send("/auth/refresh", "{}").andExpect(status().isUnauthorized());
    }

    @Test
    void logOutEndsTheRefreshToken() throws Exception {
        String token = signUp("erin").path("refreshToken").asString();

        send("/auth/logout", refresh(token)).andExpect(status().isNoContent());

        send("/auth/refresh", refresh(token)).andExpect(status().isUnauthorized());
        send("/auth/logout", "{}").andExpect(status().isNoContent());
    }

    @Test
    void meTakesTheAccessTokenAndRefusesEverythingElse() throws Exception {
        String access = signUp("fred").path("accessToken").asString();

        mvc.perform(get("/auth/me").header("Authorization", "Bearer " + access))
                .andExpect(status().isOk()).andExpect(jsonPath("$.username").value("fred"));
        mvc.perform(get("/auth/me")).andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "Bearer"));
        mvc.perform(get("/auth/me").header("Authorization", "Bearer " + access + "x")).andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "Bearer error=\"invalid_token\""));
        String simulated = issuer.simulated(java.util.List.of("rush-1")).tokens().get("rush-1");
        mvc.perform(get("/auth/me").header("Authorization", "Bearer " + simulated)).andExpect(status().isUnauthorized());
        clock.advance(Duration.ofMinutes(15));
        mvc.perform(get("/auth/me").header("Authorization", "Bearer " + access)).andExpect(status().isUnauthorized());
    }

    @Test
    void theJwksHasThePublicPartsOnly() throws Exception {
        keys.active();
        mvc.perform(get("/.well-known/jwks.json"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.keys[0].kty").value("RSA"))
                .andExpect(jsonPath("$.keys[0].kid").value(keys.active().getKeyID()))
                .andExpect(jsonPath("$.keys[0].n").isNotEmpty())
                .andExpect(jsonPath("$.keys[0].d").doesNotExist())
                .andExpect(jsonPath("$.keys[0].p").doesNotExist());
    }

    @Test
    void onlySimulatedSubjectsCanBeMinted() throws Exception {
        send("/internal/tokens", "{\"subjects\":[\"rush-a-1\",\"you-abc12345\"]}").andExpect(status().isOk())
                .andExpect(jsonPath("$.tokens['rush-a-1']").isNotEmpty())
                .andExpect(jsonPath("$.tokens['you-abc12345']").isNotEmpty())
                .andExpect(jsonPath("$.expiresAt").isNotEmpty());

        send("/internal/tokens", "{\"subjects\":[\"user-" + UUID.randomUUID() + "\"]}").andExpect(status().isBadRequest());
        send("/internal/tokens", "{\"subjects\":[\"rush-a\",\"admin\"]}").andExpect(status().isBadRequest());
        send("/internal/tokens", "{\"subjects\":[]}").andExpect(status().isBadRequest());
        send("/internal/tokens", "{}").andExpect(status().isBadRequest());
    }
}
