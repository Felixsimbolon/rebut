package io.github.felixsimbolon.rebut.demo.account;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/** With rebut.demo.lock-controls on, as on a public deploy, only the admin may start a rush or kill a container. */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@WebMvcTest(properties = "rebut.demo.lock-controls=true")
@Import(SecurityConfig.class)
class LockedControlsTests {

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

    private static RequestPostProcessor loggedIn(String role) {
        AccountPrincipal who = new AccountPrincipal(UUID.randomUUID(), "someone", null, role, null);
        return authentication(UsernamePasswordAuthenticationToken.authenticated(who, null, who.getAuthorities()));
    }

    @Test
    void aVisitorCannotStopARushOrKillAContainer() throws Exception {
        mvc.perform(post("/api/rush/stop").with(csrf())).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/rush").with(csrf())).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/services/gateway/kill").with(csrf())).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/services/gateway/start").with(csrf())).andExpect(status().isUnauthorized());
        verify(containers, never()).kill(anyString());
        verify(containers, never()).start(anyString());
    }

    @Test
    void aNormalAccountIsRefused() throws Exception {
        mvc.perform(post("/api/services/gateway/kill").with(csrf()).with(loggedIn("USER"))).andExpect(status().isForbidden());
        mvc.perform(post("/api/rush/stop").with(csrf()).with(loggedIn("USER"))).andExpect(status().isForbidden());
        verify(containers, never()).kill(anyString());
    }

    @Test
    void theAdminMayAndEveryoneMayStillWatch() throws Exception {
        when(driver.stop()).thenReturn(true);
        mvc.perform(post("/api/rush/stop").with(csrf()).with(loggedIn("ADMIN"))).andExpect(status().isOk());
        mvc.perform(post("/api/services/gateway/kill").with(csrf()).with(loggedIn("ADMIN"))).andExpect(status().isOk());
        verify(containers).kill("gateway");
        mvc.perform(get("/api/config")).andExpect(status().isOk());
    }
}
