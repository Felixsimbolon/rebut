package io.github.felixsimbolon.rebut.gateway.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.felixsimbolon.rebut.gateway.GatewayProperties;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

/** The waiting room's routes: the public draw, where a token is welcome and not required, and the queue stream. */
class BuyerIdentityFilterTests {

    private static final String DRAW = "/events/0b7f7c1e-7f55-4f9e-9a57-2f4f6d1f0a11/queue/draw";
    private static final String QUEUE_STREAM = "/events/0b7f7c1e-7f55-4f9e-9a57-2f4f6d1f0a11/queue/me/stream";

    private final TokenVerifier tokens = mock(TokenVerifier.class);
    private BuyerIdentityFilter filter;

    @BeforeEach
    void setUp() throws Exception {
        filter = new BuyerIdentityFilter(tokens, new ClientAddresses(new GatewayProperties("", "", "", List.of())),
                mock(AuthProperties.class), JsonMapper.builder().build());
        when(tokens.subject("good")).thenReturn("user-7");
        when(tokens.subject("bad")).thenThrow(TokenVerifier.InvalidToken.class);
        when(tokens.subject("unchecked")).thenThrow(IssuerKeys.Unavailable.class);
    }

    @Test
    void aGoodTokenSaysWhoIsReadingTheDrawAndNothingTheClientTypedDoes() throws Exception {
        HttpServletRequest seen = passedOn("Bearer good", "mallory");

        assertThat(seen.getHeader("X-Buyer-Id")).isEqualTo("user-7");
        assertThat(seen.getHeader("Authorization")).isNull();
    }

    @Test
    void withoutAUsableTokenTheDrawIsStillServedAndTheCallerIsNobody() throws Exception {
        for (String authorization : new String[] {null, "Basic bWFsbG9yeTp4", "Bearer bad", "Bearer unchecked"}) {
            HttpServletRequest seen = passedOn(authorization, "mallory");

            assertThat(seen.getHeader("X-Buyer-Id")).as("%s", authorization).isNull();
            assertThat(seen.getHeader("Authorization")).as("%s", authorization).isNull();
        }
    }

    @Test
    void theQueueStreamIsABuyersRouteLikeThePoll() throws Exception {
        assertThat(passedOn(QUEUE_STREAM, "Bearer good", "mallory").getHeader("X-Buyer-Id")).isEqualTo("user-7");

        MockHttpServletResponse refused = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest("GET", QUEUE_STREAM), refused, (passed, response) -> {
            throw new AssertionError("passed on without a token");
        });
        assertThat(refused.getStatus()).isEqualTo(401);
    }

    /** The request as the routes see it; fails when the filter answers by itself. */
    private HttpServletRequest passedOn(String authorization, String claimedBuyer) throws Exception {
        return passedOn(DRAW, authorization, claimedBuyer);
    }

    private HttpServletRequest passedOn(String path, String authorization, String claimedBuyer) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
        request.addHeader("X-Buyer-Id", claimedBuyer);
        if (authorization != null) {
            request.addHeader("Authorization", authorization);
        }
        AtomicReference<HttpServletRequest> seen = new AtomicReference<>();
        filter.doFilter(request, new MockHttpServletResponse(),
                (passed, response) -> seen.set((HttpServletRequest) passed));
        assertThat(seen.get()).as("passed on with %s", authorization).isNotNull();
        return seen.get();
    }
}
