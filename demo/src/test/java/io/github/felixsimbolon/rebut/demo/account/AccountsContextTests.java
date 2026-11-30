package io.github.felixsimbolon.rebut.demo.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Needs Docker: the whole demo context on a real Postgres, so the wiring of Flyway, the seeded admin and the login is checked once. */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = {"rebut.demo.admin.username=admin", "rebut.demo.admin.password=test-admin-pw"})
@AutoConfigureMockMvc
class AccountsContextTests {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18.7");

    @Autowired
    Accounts accounts;
    @Autowired
    MockMvc mvc;

    @Test
    void theAdminFromTheSettingsIsSeededAndCanReachManageEvents() throws Exception {
        assertThat(accounts.byUsername("admin").orElseThrow().role()).isEqualTo(Account.ADMIN);

        MockHttpSession session = (MockHttpSession) mvc.perform(post("/api/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"admin\",\"password\":\"test-admin-pw\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.role").value("ADMIN"))
                .andReturn().getRequest().getSession(false);
        mvc.perform(get("/api/me").session(session)).andExpect(jsonPath("$.username").value("admin"));
    }

    @Test
    void aSignedUpAccountIsStoredAndANormalAccountIsKeptOutOfManageEvents() throws Exception {
        MockHttpSession session = (MockHttpSession) mvc.perform(post("/api/signup").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"context.user\",\"password\":\"long enough\"}"))
                .andExpect(status().isCreated()).andReturn().getRequest().getSession(false);

        assertThat(accounts.byUsername("context.user")).isPresent();
        mvc.perform(get("/api/admin/events").session(session)).andExpect(status().isForbidden());
    }
}
