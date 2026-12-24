package io.github.felixsimbolon.rebut.demo.account;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.felixsimbolon.rebut.demo.identity.IdentityClient;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Needs Docker: the whole demo context on a real Postgres, with identity mocked. */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class DemoContextTests {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18.7");

    @MockitoBean
    IdentityClient identity;
    @Autowired
    MockMvc mvc;

    @Test
    void theWholeContextStartsAndANormalAccountIsKeptOutOfManageEvents() throws Exception {
        when(identity.signUp(anyString(), anyString(), org.mockito.ArgumentMatchers.isNull(), anyString()))
                .thenReturn(TestGrants.accepted(201, "context.user", "USER"));

        MockHttpSession session = (MockHttpSession) mvc.perform(post("/api/signup").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"context.user\",\"password\":\"long enough\"}"))
                .andExpect(status().isCreated()).andReturn().getRequest().getSession(false);

        mvc.perform(get("/api/admin/events").session(session)).andExpect(status().isForbidden());
    }
}
