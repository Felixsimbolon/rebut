package io.github.felixsimbolon.rebut.demo.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;

class SessionTokensTests {

    private final IdentityClient identity = mock(IdentityClient.class);
    private final TestClock clock = new TestClock();
    private final SessionTokens tokens =
            new SessionTokens(identity, clock, Duration.ofMinutes(1), grant("access-1", "refresh-1"));

    private static IdentityClient.Grant grant(String access, String refresh) {
        return new IdentityClient.Grant(access, 900, refresh, null);
    }

    private static IdentityClient.Answer refreshed(String access, String refresh) {
        return new IdentityClient.Answer(200, grant(access, refresh), null, null);
    }

    @Test
    void theTokenIsKeptUntilShortlyBeforeItExpiresAndThenReplacedWithTheNewestRefreshToken() throws Exception {
        when(identity.refresh("refresh-1")).thenReturn(refreshed("access-2", "refresh-2"));
        when(identity.refresh("refresh-2")).thenReturn(refreshed("access-3", "refresh-3"));

        clock.advance(Duration.ofMinutes(13));
        assertThat(tokens.value()).isEqualTo("access-1");
        verify(identity, never()).refresh(anyString());

        clock.advance(Duration.ofMinutes(1));
        assertThat(tokens.value()).isEqualTo("access-2");
        assertThat(tokens.value()).isEqualTo("access-2");

        clock.advance(Duration.ofMinutes(15));
        assertThat(tokens.value()).isEqualTo("access-3");
    }

    @Test
    void requestsOfOneSessionRefreshOnce() throws Exception {
        when(identity.refresh("refresh-1")).thenReturn(refreshed("access-2", "refresh-2"));
        clock.advance(Duration.ofMinutes(15));

        List<Future<String>> values = new ArrayList<>();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 20; i++) {
                values.add(pool.submit(tokens::value));
            }
        }

        for (Future<String> value : values) {
            assertThat(value.get()).isEqualTo("access-2");
        }
        verify(identity, times(1)).refresh("refresh-1");
    }

    @Test
    void aRefusedRefreshEndsTheSession() throws Exception {
        when(identity.refresh("refresh-1")).thenReturn(new IdentityClient.Answer(401, null, "not valid", null));
        clock.advance(Duration.ofMinutes(15));

        assertThatThrownBy(tokens::value).isInstanceOf(SessionExpired.class);
    }

    @Test
    void anUnreachableIdentityOnlyFailsOnceTheTokenHasExpired() throws Exception {
        when(identity.refresh("refresh-1")).thenThrow(new IOException("connection refused"));

        clock.advance(Duration.ofSeconds(870));
        assertThat(tokens.value()).isEqualTo("access-1");

        clock.advance(Duration.ofMinutes(1));
        assertThatThrownBy(tokens::value).isInstanceOf(IOException.class);
    }

    @Test
    void afterClosingNothingIsRefreshed() throws Exception {
        assertThat(tokens.close()).isEqualTo("refresh-1");
        clock.advance(Duration.ofHours(1));

        assertThat(tokens.value()).isEqualTo("access-1");
        verify(identity, never()).refresh(anyString());
        assertThat(tokens.toString()).doesNotContain("access-1", "refresh-1");
    }
}
