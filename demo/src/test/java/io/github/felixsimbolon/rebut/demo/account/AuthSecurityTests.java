package io.github.felixsimbolon.rebut.demo.account;

import static io.github.felixsimbolon.rebut.demo.account.TestGrants.accepted;
import static io.github.felixsimbolon.rebut.demo.account.TestGrants.account;
import static io.github.felixsimbolon.rebut.demo.account.TestGrants.refused;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.felixsimbolon.rebut.demo.admin.AdminProxy;
import io.github.felixsimbolon.rebut.demo.buy.Buyer;
import io.github.felixsimbolon.rebut.demo.buy.BuyerProxy;
import io.github.felixsimbolon.rebut.demo.buy.BuyerProxy.Place;
import io.github.felixsimbolon.rebut.demo.buy.BuyerProxy.Proxied;
import io.github.felixsimbolon.rebut.demo.buy.PaymentProxy;
import io.github.felixsimbolon.rebut.demo.buy.StreamRelay;
import io.github.felixsimbolon.rebut.demo.buy.TicketProxy;
import io.github.felixsimbolon.rebut.demo.docker.Containers;
import io.github.felixsimbolon.rebut.demo.identity.IdentityClient;
import io.github.felixsimbolon.rebut.demo.identity.SessionExpired;
import io.github.felixsimbolon.rebut.demo.identity.SessionTokens;
import io.github.felixsimbolon.rebut.demo.identity.SimTokens;
import io.github.felixsimbolon.rebut.demo.rush.EventLog;
import io.github.felixsimbolon.rebut.demo.rush.RushDriver;
import io.github.felixsimbolon.rebut.demo.stream.SnapshotHub;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * The real security chain and controllers with the other services mocked: who may call what, and what is done with
 * identity's tokens. The csrf() helper changes the shared filter chain for good, so the context is dropped after this
 * class and the real cookie flow is tested in CsrfCookieTests.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@WebMvcTest
@Import(SecurityConfig.class)
class AuthSecurityTests {

    private static final String VISITOR = "abcd1234efgh5678";
    private static final String CODE = "1234567890123456";
    /** MockMvc's remote address. */
    private static final String ADDRESS = "127.0.0.1";

    @Autowired
    MockMvc mvc;
    @MockitoBean
    IdentityClient identity;
    @MockitoBean
    SimTokens simTokens;
    @MockitoBean
    BuyerProxy buyer;
    @MockitoBean
    TicketProxy ticketProxy;
    @MockitoBean
    PaymentProxy payments;
    @MockitoBean
    StreamRelay streams;
    @MockitoBean
    AdminProxy admin;
    @MockitoBean
    RushDriver driver;
    @MockitoBean
    Containers containers;
    @MockitoBean
    SnapshotHub hub;
    @MockitoBean
    EventLog log;

    private static String json(String username, String password) {
        return "{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}";
    }

    private MockHttpSession logIn(String username) throws Exception {
        when(identity.logIn(username, "long enough", ADDRESS)).thenReturn(accepted(200, username, "USER"));
        MvcResult result = mvc.perform(post("/api/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(json(username, "long enough")))
                .andExpect(status().isOk()).andReturn();
        return (MockHttpSession) result.getRequest().getSession(false);
    }

    private SessionTokens tokens() {
        return new SessionTokens(identity, Clock.systemUTC(), Duration.ofMinutes(1),
                TestGrants.grant(account("someone", "USER")));
    }

    private static RequestPostProcessor loggedIn(UUID id, String role, SessionTokens tokens) {
        AccountPrincipal who = new AccountPrincipal(id, "someone", null, role, tokens);
        return authentication(UsernamePasswordAuthenticationToken.authenticated(who, null, who.getAuthorities()));
    }

    @Test
    void aSignUpLogsTheNewAccountInAndTheTokensNeverReachThePage() throws Exception {
        when(identity.signUp("alice", "long enough", "alice@example.com", ADDRESS))
                .thenReturn(accepted(201, "alice", "USER"));
        when(identity.me(TestGrants.ACCESS)).thenReturn(Optional.of(account("alice", "USER")));

        MvcResult signedUp = mvc.perform(post("/api/signup").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"alice\",\"password\":\"long enough\",\"email\":\"alice@example.com\"}"))
                .andExpect(status().isCreated()).andReturn();
        MvcResult me = mvc.perform(get("/api/me").session((MockHttpSession) signedUp.getRequest().getSession(false)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authenticated").value(true))
                .andExpect(jsonPath("$.username").value("alice"))
                .andExpect(jsonPath("$.email").value("alice@example.com"))
                .andExpect(jsonPath("$.role").value("USER"))
                .andReturn();

        for (MvcResult result : new MvcResult[] {signedUp, me}) {
            assertThat(result.getResponse().getContentAsString())
                    .doesNotContain(TestGrants.ACCESS, TestGrants.REFRESH);
        }
        assertThat(String.valueOf(signedUp.getRequest().getSession(false).getAttribute("SPRING_SECURITY_CONTEXT")))
                .doesNotContain(TestGrants.ACCESS, TestGrants.REFRESH);
    }

    @Test
    void identitysRefusalsReachThePageWithItsMessageAndRetryAfter() throws Exception {
        when(identity.signUp(eq("al"), anyString(), isNull(), anyString()))
                .thenReturn(refused(400, "The username needs 3 to 32 characters.", null));
        when(identity.signUp(eq("taken"), anyString(), isNull(), anyString()))
                .thenReturn(refused(409, "That username is taken. Pick another.", null));
        when(identity.logIn(eq("carol"), anyString(), anyString()))
                .thenReturn(refused(401, "Wrong username or password.", null));
        when(identity.logIn(eq("dan"), anyString(), anyString()))
                .thenReturn(refused(429, "Too many wrong tries. Wait 60 seconds and try again.", 60L));

        mvc.perform(post("/api/signup").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(json("al", "long enough")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("The username needs 3 to 32 characters."));
        mvc.perform(post("/api/signup").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(json("taken", "long enough")))
                .andExpect(status().isConflict());
        mvc.perform(post("/api/login").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(json("carol", "not the one")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("Wrong username or password."));
        mvc.perform(post("/api/login").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(json("dan", "long enough")))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "60"));
    }

    @Test
    void anUnreachableIdentityIs502OnLogInAndKeepsAnExistingLogin() throws Exception {
        MockHttpSession session = logIn("erin");
        when(identity.logIn(eq("frank"), anyString(), anyString())).thenThrow(new IOException("connection refused"));
        when(identity.me(anyString())).thenThrow(new IOException("connection refused"));

        mvc.perform(post("/api/login").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(json("frank", "long enough")))
                .andExpect(status().isBadGateway());
        mvc.perform(get("/api/me").session(session))
                .andExpect(jsonPath("$.authenticated").value(true))
                .andExpect(jsonPath("$.username").value("erin"));
    }

    @Test
    void aTokenIdentityNoLongerAcceptsEndsTheSession() throws Exception {
        MockHttpSession session = logIn("gina");
        when(identity.me(TestGrants.ACCESS)).thenReturn(Optional.empty());

        mvc.perform(get("/api/me").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authenticated").value(false));

        assertThat(session.isInvalid()).isTrue();
    }

    @Test
    void anExpiredLoginIsAnswered401AndEndsTheSession() throws Exception {
        MockHttpSession session = logIn("hank");
        when(buyer.orders(any())).thenThrow(new SessionExpired());

        mvc.perform(get("/api/store/orders").session(session))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("Log in to do this."));

        assertThat(session.isInvalid()).isTrue();
    }

    @Test
    void loggingOutRevokesTheRefreshTokenAndEndsTheSession() throws Exception {
        MockHttpSession session = logIn("ivy");

        mvc.perform(post("/api/logout").with(csrf()).session(session)).andExpect(status().isNoContent());

        verify(identity).logOut(TestGrants.REFRESH);
        assertThat(session.isInvalid()).isTrue();
    }

    @Test
    void theLoadTestPageEndpointsStillWorkOnceTheTokenIsSent() throws Exception {
        when(driver.stop()).thenReturn(true);

        mvc.perform(post("/api/rush/stop")).andExpect(status().isForbidden());
        mvc.perform(post("/api/rush/stop").with(csrf())).andExpect(status().isOk()).andExpect(jsonPath("$.stopped").value(true));
        mvc.perform(post("/api/services/gateway/kill").with(csrf())).andExpect(status().isOk());
        verify(containers).kill("gateway");
        mvc.perform(get("/api/config")).andExpect(status().isOk());
    }

    @Test
    void theLoadTestPagesBuyPanelStaysOpen() throws Exception {
        when(buyer.events(ADDRESS)).thenReturn(new Proxied(200, "[]", null));

        mvc.perform(get("/api/buy/events").header("X-Visitor-Id", VISITOR)).andExpect(status().isOk());
    }

    @Test
    void theManageEventsEndpointsNeedAnAdmin() throws Exception {
        when(admin.events(any())).thenReturn(new Proxied(200, "[]", null));

        mvc.perform(get("/api/admin/events")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/admin/events").with(loggedIn(UUID.randomUUID(), "USER", tokens())))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("This needs an admin account."));
        mvc.perform(post("/api/admin/events").with(csrf()).with(loggedIn(UUID.randomUUID(), "USER", tokens()))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"x\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/events").with(loggedIn(UUID.randomUUID(), "ADMIN", tokens()))).andExpect(status().isOk());
    }

    @Test
    void readingEventsIsOpenButStillNamesTheTab() throws Exception {
        when(buyer.events(ADDRESS)).thenReturn(new Proxied(200, "[]", null));

        mvc.perform(get("/api/store/events").header("X-Visitor-Id", VISITOR)).andExpect(status().isOk());
        mvc.perform(get("/api/store/events")).andExpect(status().isBadRequest());
    }

    @Test
    void orderingAndMyOrdersNeedALogin() throws Exception {
        mvc.perform(get("/api/store/orders")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("Log in to do this."));
        mvc.perform(post("/api/store/events/" + UUID.randomUUID() + "/queue").with(csrf())).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/store/events/" + UUID.randomUUID() + "/orders").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{}")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/store/orders/" + UUID.randomUUID() + "/pay").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"card\":\"ok\"}")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/store/orders/" + UUID.randomUUID() + "/stream")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/store/events/" + UUID.randomUUID() + "/queue/stream")).andExpect(status().isUnauthorized());
        verify(buyer, never()).orders(any());
        verifyNoInteractions(streams);
    }

    @Test
    void aLoggedInPersonBuysWithTheirOwnTokens() throws Exception {
        UUID id = UUID.randomUUID();
        UUID event = UUID.randomUUID();
        UUID category = UUID.randomUUID();
        UUID order = UUID.randomUUID();
        SessionTokens tokens = tokens();
        Buyer them = new Buyer("user-" + id, tokens);
        when(buyer.orders(them)).thenReturn(new Proxied(200, "[]", null));
        when(buyer.place(eq(them), eq(event), any())).thenReturn(new Proxied(202, "{}", null));
        when(buyer.pay(them, order, "ok")).thenReturn(new Proxied(202, "{}", null));

        mvc.perform(get("/api/store/orders").with(loggedIn(id, "USER", tokens))).andExpect(status().isOk());
        mvc.perform(post("/api/store/events/" + event + "/orders").with(csrf()).with(loggedIn(id, "USER", tokens))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"categoryId\":\"" + category + "\",\"quantity\":2,\"idempotencyKey\":\"k1\",\"email\":\"a@example.com\"}"))
                .andExpect(status().isAccepted());
        mvc.perform(post("/api/store/orders/" + order + "/pay").with(csrf()).with(loggedIn(id, "USER", tokens))
                .contentType(MediaType.APPLICATION_JSON).content("{\"card\":\"ok\"}")).andExpect(status().isAccepted());

        verify(buyer).place(them, event, new Place(category, 2, null, "k1", "a@example.com"));
    }

    @Test
    void myTicketsAndBuyingAListingNeedALoginAndReadingListingsDoesNot() throws Exception {
        UUID event = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        when(ticketProxy.listings(ADDRESS, event)).thenReturn(new Proxied(200, "[]", null));

        mvc.perform(get("/api/store/events/" + event + "/listings").header("X-Visitor-Id", VISITOR))
                .andExpect(status().isOk());
        mvc.perform(get("/api/store/events/" + event + "/listings")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/store/tickets")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/store/resales")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/store/tickets/claim").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"AAAA\"}")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/store/listings/" + id + "/reserve").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"idempotencyKey\":\"k1\"}")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/store/tickets/" + id + "/listing").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"price\":1}")).andExpect(status().isUnauthorized());
    }

    @Test
    void aVisitorIdThatLooksLikeAnAccountIdCannotBecomeOne() {
        String planted = "user-" + UUID.randomUUID();

        assertThat(BuyerProxy.visitorBuyer(planted)).isEqualTo("you-" + planted);
    }

    @Test
    void rebutPayNeedsNoLoginAndIsCountedByTheCallersAddress() throws Exception {
        when(payments.payment(ADDRESS, CODE)).thenReturn(new Proxied(200, "{\"amount\":150000}", null));
        when(payments.pay(ADDRESS, CODE, "ok", "click-1")).thenReturn(new Proxied(202, "{}", null));
        when(payments.pay(anyString(), eq("0000000000000000"), eq("ok"), isNull())).thenReturn(new Proxied(404, "{\"message\":\"No payment with this code\"}", null));

        mvc.perform(get("/api/pay/" + CODE).header("X-Visitor-Id", VISITOR))
                .andExpect(status().isOk()).andExpect(content().json("{\"amount\":150000}"));
        mvc.perform(post("/api/pay/" + CODE).with(csrf()).header("Idempotency-Key", "click-1")
                .contentType(MediaType.APPLICATION_JSON).content("{\"card\":\"ok\"}")).andExpect(status().isAccepted());
        mvc.perform(post("/api/pay/0000000000000000").with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{\"card\":\"ok\"}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void aPaymentStatusPassesThroughUnchangedLikeA410() throws Exception {
        when(payments.pay(anyString(), eq(CODE), eq("ok"), isNull()))
                .thenReturn(new Proxied(410, "{\"message\":\"This payment code has expired\"}", null));

        mvc.perform(post("/api/pay/" + CODE).with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{\"card\":\"ok\"}"))
                .andExpect(status().isGone())
                .andExpect(jsonPath("$.message").value("This payment code has expired"));
    }
}
