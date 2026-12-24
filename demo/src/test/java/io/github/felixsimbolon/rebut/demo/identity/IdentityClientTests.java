package io.github.felixsimbolon.rebut.demo.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.felixsimbolon.rebut.demo.Upstream;
import io.github.felixsimbolon.rebut.demo.Upstream.Reply;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** The bodies here are identity's, as its controller tests shape them. */
class IdentityClientTests {

    private final Upstream http = mock(Upstream.class);
    private final IdentityClient client = new IdentityClient(http, JsonMapper.builder().build(),
            new IdentityProperties("http://identity", Duration.ofMinutes(1)));

    @Test
    void aLogInReadsTheTokensAndTheAccountAndSendsTheBrowsersAddress() throws Exception {
        when(http.post(anyString(), anyString(), anyMap())).thenReturn(new Reply(200, """
                {"accessToken":"a","tokenType":"Bearer","expiresAt":"2027-01-01T00:15:00Z","expiresIn":900,
                 "refreshToken":"r","account":{"id":"0b7f7c1e-7f55-4f9e-9a57-2f4f6d1f0a11","username":"alice",
                 "role":"USER","email":null}}""", null));

        IdentityClient.Answer answer = client.logIn("alice", "long enough", "203.0.113.5");

        assertThat(answer.grant().accessToken()).isEqualTo("a");
        assertThat(answer.grant().refreshToken()).isEqualTo("r");
        assertThat(answer.grant().expiresIn()).isEqualTo(900);
        assertThat(answer.grant().account().username()).isEqualTo("alice");
        assertThat(answer.grant().account().email()).isNull();
        verify(http).post(eq("http://identity/auth/login"), anyString(),
                eq(Map.of("X-Client-Address", "203.0.113.5")));
    }

    @Test
    void aRefusalKeepsIdentitysWordsAndRetryAfter() throws Exception {
        when(http.post(anyString(), anyString(), anyMap())).thenReturn(
                new Reply(429, "{\"status\":429,\"detail\":\"Too many wrong tries.\"}", 60L));

        IdentityClient.Answer answer = client.logIn("alice", "nope", "203.0.113.5");

        assertThat(answer.grant()).isNull();
        assertThat(answer.message()).isEqualTo("Too many wrong tries.");
        assertThat(answer.retryAfter()).isEqualTo(60L);
    }

    @Test
    void mintedTokensAreReadBySubject() throws Exception {
        when(http.post(anyString(), anyString(), anyMap())).thenReturn(new Reply(200,
                "{\"tokens\":{\"rush-1\":\"t1\"},\"expiresAt\":\"2027-01-01T00:05:00Z\"}", null));

        IdentityClient.Minted minted = client.mint(List.of("rush-1"));

        assertThat(minted.tokens()).containsEntry("rush-1", "t1");
        assertThat(minted.expiresAt()).isEqualTo("2027-01-01T00:05:00Z");
    }
}
