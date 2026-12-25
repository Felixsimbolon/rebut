package io.github.felixsimbolon.rebut.demo.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.felixsimbolon.rebut.demo.admin.AdminProxy;
import io.github.felixsimbolon.rebut.demo.buy.BuyerProxy;
import io.github.felixsimbolon.rebut.demo.buy.PaymentProxy;
import io.github.felixsimbolon.rebut.demo.buy.StreamRelay;
import io.github.felixsimbolon.rebut.demo.buy.TicketProxy;
import io.github.felixsimbolon.rebut.demo.docker.Containers;
import io.github.felixsimbolon.rebut.demo.identity.IdentityClient;
import io.github.felixsimbolon.rebut.demo.identity.SimTokens;
import io.github.felixsimbolon.rebut.demo.rush.EventLog;
import io.github.felixsimbolon.rebut.demo.rush.RushDriver;
import io.github.felixsimbolon.rebut.demo.stream.SnapshotHub;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/** The real token cookie and header, never the csrf() helper, which would replace the repository these tests exercise. */
@WebMvcTest
@Import(SecurityConfig.class)
class CsrfCookieTests {

    @Autowired
    MockMvc mvc;
    @MockitoBean
    IdentityClient identity;
    @MockitoBean
    SimTokens tokens;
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

    private static final String LOGIN = "{\"username\":\"nobody\",\"password\":\"whatever1\"}";

    /** The mock response prints no SameSite attribute; that one is checked against a running demo. */
    private static String tokenOf(MvcResult result) {
        String header = result.getResponse().getHeaders("Set-Cookie").get(0);
        return header.substring("XSRF-TOKEN=".length(), header.indexOf(';'));
    }

    @Test
    void meHandsOutTheTokenCookieThePageCanRead() throws Exception {
        MvcResult result = mvc.perform(get("/api/me")).andExpect(status().isOk()).andReturn();

        assertThat(result.getResponse().getHeaders("Set-Cookie")).singleElement().asString()
                .startsWith("XSRF-TOKEN=").doesNotContain("HttpOnly");
    }

    @Test
    void aCallWithoutTheTokenIsRefusedAndOneWithTheCookieValueInTheHeaderPasses() throws Exception {
        mvc.perform(post("/api/login").contentType(MediaType.APPLICATION_JSON).content(LOGIN))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("security token")));

        when(identity.logIn(anyString(), anyString(), anyString()))
                .thenReturn(TestGrants.refused(401, "Wrong username or password.", null));
        String token = tokenOf(mvc.perform(get("/api/me")).andReturn());
        mvc.perform(post("/api/login").contentType(MediaType.APPLICATION_JSON).content(LOGIN)
                        .cookie(new Cookie("XSRF-TOKEN", token)).header("X-XSRF-TOKEN", token))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/login").contentType(MediaType.APPLICATION_JSON).content(LOGIN)
                        .cookie(new Cookie("XSRF-TOKEN", token)).header("X-XSRF-TOKEN", "some other value"))
                .andExpect(status().isForbidden());
    }

    @Test
    void theLoadTestPagesPostsNeedTheTokenToo() throws Exception {
        when(driver.stop()).thenReturn(true);
        String token = tokenOf(mvc.perform(get("/api/me")).andReturn());

        mvc.perform(post("/api/rush/stop")).andExpect(status().isForbidden());
        mvc.perform(post("/api/rush/stop").cookie(new Cookie("XSRF-TOKEN", token)).header("X-XSRF-TOKEN", token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.stopped").value(true));
        mvc.perform(post("/api/services/gateway/kill").cookie(new Cookie("XSRF-TOKEN", token)).header("X-XSRF-TOKEN", token))
                .andExpect(status().isOk());
        verify(containers).kill("gateway");
    }
}
