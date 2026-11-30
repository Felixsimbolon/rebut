package io.github.felixsimbolon.rebut.demo.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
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
import io.github.felixsimbolon.rebut.demo.buy.BuyerProxy;
import io.github.felixsimbolon.rebut.demo.buy.BuyerProxy.Place;
import io.github.felixsimbolon.rebut.demo.buy.BuyerProxy.Proxied;
import io.github.felixsimbolon.rebut.demo.buy.PaymentProxy;
import io.github.felixsimbolon.rebut.demo.docker.Containers;
import io.github.felixsimbolon.rebut.demo.rush.EventLog;
import io.github.felixsimbolon.rebut.demo.rush.RushDriver;
import io.github.felixsimbolon.rebut.demo.stream.SnapshotHub;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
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
 * The real security chain and controllers with the other services mocked: who may call what, and what the gateway is told.
 * The csrf() helper changes the shared filter chain for good, so the context is dropped after this class and the real
 * cookie flow is tested in CsrfCookieTests.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@WebMvcTest
@Import({SecurityConfig.class, AccountService.class, AuthSecurityTests.Beans.class})
class AuthSecurityTests {

    @TestConfiguration
    static class Beans {

        @Bean
        TestAccounts accounts() {
            return new TestAccounts();
        }
    }

    private static final String VISITOR = "abcd1234efgh5678";
    private static final String CODE = "1234567890123456";

    @Autowired
    MockMvc mvc;
    @Autowired
    TestAccounts accounts;
    @MockitoBean
    BuyerProxy buyer;
    @MockitoBean
    PaymentProxy payments;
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

    @BeforeEach
    void emptyAccounts() {
        accounts.byName.clear();
    }

    private static String json(String username, String password) {
        return "{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}";
    }

    private MockHttpSession signUp(String username) throws Exception {
        MvcResult result = mvc.perform(post("/api/signup").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + username + "\",\"password\":\"long enough\",\"email\":\"" + username + "@example.com\"}"))
                .andExpect(status().isCreated()).andReturn();
        return (MockHttpSession) result.getRequest().getSession(false);
    }

    private static RequestPostProcessor loggedIn(UUID id, String role) {
        AccountPrincipal who = new AccountPrincipal(id, "someone", null, role, null);
        return authentication(UsernamePasswordAuthenticationToken.authenticated(who, null, who.getAuthorities()));
    }

    @Test
    void aSignUpLogsTheNewAccountIn() throws Exception {
        MockHttpSession session = signUp("alice");

        mvc.perform(get("/api/me").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authenticated").value(true))
                .andExpect(jsonPath("$.username").value("alice"))
                .andExpect(jsonPath("$.email").value("alice@example.com"))
                .andExpect(jsonPath("$.role").value("USER"));
        assertThat(accounts.byName.get("alice").passwordHash()).startsWith("$2");
    }

    @Test
    void theSessionHoldsNoPasswordHash() throws Exception {
        MockHttpSession session = signUp("amy");

        Object context = session.getAttribute("SPRING_SECURITY_CONTEXT");
        assertThat(String.valueOf(context)).doesNotContain("$2");
    }

    @Test
    void aBadSignUpIs400WithTheRuleAndATakenNameIs409() throws Exception {
        mvc.perform(post("/api/signup").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(json("al", "long enough")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("3 to 32")));
        mvc.perform(post("/api/signup").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(json("alice", "short")))
                .andExpect(status().isBadRequest());
        signUp("alice");
        mvc.perform(post("/api/signup").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(json("Alice", "long enough")))
                .andExpect(status().isConflict());
    }

    @Test
    void loggingInWithTheRightPasswordStartsASession() throws Exception {
        signUp("bob");

        MvcResult result = mvc.perform(post("/api/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(json("Bob", "long enough")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.username").value("bob")).andReturn();

        mvc.perform(get("/api/me").session((MockHttpSession) result.getRequest().getSession(false)))
                .andExpect(jsonPath("$.authenticated").value(true));
    }

    @Test
    void aWrongPasswordAndAnUnknownNameGetTheSameAnswer() throws Exception {
        signUp("carol");

        String wrong = mvc.perform(post("/api/login").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(json("carol", "not the one")))
                .andExpect(status().isUnauthorized()).andReturn().getResponse().getContentAsString();
        String unknown = mvc.perform(post("/api/login").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(json("nobody", "not the one")))
                .andExpect(status().isUnauthorized()).andReturn().getResponse().getContentAsString();

        assertThat(wrong).isEqualTo(unknown).contains("Wrong username or password");
    }

    @Test
    void afterFiveWrongTriesEvenTheRightPasswordWaits() throws Exception {
        signUp("dan");
        for (int i = 0; i < LoginLimiter.MAX_FAILS_PER_USERNAME; i++) {
            mvc.perform(post("/api/login").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(json("dan", "wrong one " + i)))
                    .andExpect(status().isUnauthorized());
        }

        mvc.perform(post("/api/login").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(json("dan", "long enough")))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"));
    }

    @Test
    void loggingOutEndsTheSession() throws Exception {
        MockHttpSession session = signUp("erin");

        mvc.perform(post("/api/logout").with(csrf()).session(session)).andExpect(status().isNoContent());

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
    void theLoadTestPagesBuyPanelStaysOpenAndKeepsTheTabsOwnBuyerId() throws Exception {
        when(buyer.events("you-" + VISITOR)).thenReturn(new Proxied(200, "[]", null));

        mvc.perform(get("/api/buy/events").header("X-Visitor-Id", VISITOR)).andExpect(status().isOk());
    }

    @Test
    void theManageEventsEndpointsNeedAnAdmin() throws Exception {
        when(admin.events(any())).thenReturn(new Proxied(200, "[]", null));

        mvc.perform(get("/api/admin/events")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/admin/events").with(loggedIn(UUID.randomUUID(), "USER")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("This needs an admin account."));
        mvc.perform(post("/api/admin/events").with(csrf()).with(loggedIn(UUID.randomUUID(), "USER"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"x\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/events").with(loggedIn(UUID.randomUUID(), "ADMIN"))).andExpect(status().isOk());
    }

    @Test
    void readingEventsIsOpenAndUsesTheTabsVisitorId() throws Exception {
        when(buyer.events("you-" + VISITOR)).thenReturn(new Proxied(200, "[]", null));

        mvc.perform(get("/api/store/events").header("X-Visitor-Id", VISITOR)).andExpect(status().isOk());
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
        verify(buyer, never()).orders(anyString());
    }

    @Test
    void aLoggedInPersonBuysAsUserDashTheirAccountId() throws Exception {
        UUID id = UUID.randomUUID();
        UUID event = UUID.randomUUID();
        UUID category = UUID.randomUUID();
        UUID order = UUID.randomUUID();
        when(buyer.orders("user-" + id)).thenReturn(new Proxied(200, "[]", null));
        when(buyer.place(eq("user-" + id), eq(event), any())).thenReturn(new Proxied(202, "{}", null));
        when(buyer.pay("user-" + id, order, "ok")).thenReturn(new Proxied(202, "{}", null));

        mvc.perform(get("/api/store/orders").with(loggedIn(id, "USER"))).andExpect(status().isOk());
        mvc.perform(post("/api/store/events/" + event + "/orders").with(csrf()).with(loggedIn(id, "USER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"categoryId\":\"" + category + "\",\"quantity\":2,\"idempotencyKey\":\"k1\",\"email\":\"a@example.com\"}"))
                .andExpect(status().isAccepted());
        mvc.perform(post("/api/store/orders/" + order + "/pay").with(csrf()).with(loggedIn(id, "USER"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"card\":\"ok\"}")).andExpect(status().isAccepted());

        verify(buyer).place("user-" + id, event, new Place(category, 2, null, "k1", "a@example.com"));
    }

    @Test
    void aVisitorIdThatLooksLikeAnAccountIdCannotBecomeOne() {
        String planted = "user-" + UUID.randomUUID();

        assertThat(BuyerProxy.visitorBuyer(planted)).isEqualTo("you-" + planted);
    }

    @Test
    void rebutPayNeedsNoLogin() throws Exception {
        when(payments.payment(anyString(), eq(CODE))).thenReturn(new Proxied(200, "{\"amount\":150000}", null));
        when(payments.pay(anyString(), eq(CODE), eq("ok"), eq("click-1"))).thenReturn(new Proxied(202, "{}", null));
        when(payments.pay(anyString(), eq("0000000000000000"), eq("ok"), isNull())).thenReturn(new Proxied(404, "{\"message\":\"No payment with this code\"}", null));

        mvc.perform(get("/api/pay/" + CODE).header("X-Visitor-Id", VISITOR))
                .andExpect(status().isOk()).andExpect(content().json("{\"amount\":150000}"));
        mvc.perform(post("/api/pay/" + CODE).with(csrf()).header("Idempotency-Key", "click-1")
                .contentType(MediaType.APPLICATION_JSON).content("{\"card\":\"ok\"}")).andExpect(status().isAccepted());
        mvc.perform(post("/api/pay/0000000000000000").with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{\"card\":\"ok\"}"))
                .andExpect(status().isNotFound());
        verify(payments).payment("pay-" + VISITOR, CODE);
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
