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
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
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

    /** One request of the session, started while another one is inside identity's refresh. */
    private final class Request extends Thread {
        private volatile String value;
        private volatile Exception failure;

        @Override
        public void run() {
            try {
                value = tokens.value();
            } catch (Exception e) {
                failure = e;
            }
        }
    }

    /** Runs two requests so that the second arrives while the first one's refresh has not answered yet. */
    private List<Request> twoRequestsDuringOneRefresh(Callable<IdentityClient.Answer> answer) throws Exception {
        CountDownLatch refreshing = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(identity.refresh("refresh-1")).thenAnswer(call -> {
            refreshing.countDown();
            assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
            return answer.call();
        });
        Request first = new Request();
        Request second = new Request();
        first.start();
        assertThat(refreshing.await(10, TimeUnit.SECONDS)).isTrue();
        second.start();
        // Waiting for the first: for its lock, or, were there no lock, inside the same held-back identity call.
        Instant deadline = Instant.now().plusSeconds(10);
        while (second.getState() == Thread.State.NEW || second.getState() == Thread.State.RUNNABLE) {
            assertThat(Instant.now()).isBefore(deadline);
            Thread.onSpinWait();
        }
        release.countDown();
        first.join(10_000);
        second.join(10_000);
        return List.of(first, second);
    }

    @Test
    void aRequestThatArrivesDuringARefreshWaitsForItAndUsesItsToken() throws Exception {
        clock.advance(Duration.ofMinutes(15));

        List<Request> requests = twoRequestsDuringOneRefresh(() -> refreshed("access-2", "refresh-2"));

        assertThat(requests).extracting(request -> request.value).containsExactly("access-2", "access-2");
        verify(identity, times(1)).refresh(anyString());
    }

    @Test
    void aRequestThatWaitedForAFailedRefreshDoesNotSendTheSameTokenAgain() throws Exception {
        clock.advance(Duration.ofMinutes(15));

        List<Request> requests = twoRequestsDuringOneRefresh(() -> {
            throw new IOException("the answer got lost");
        });

        assertThat(requests).allSatisfy(request -> assertThat(request.failure).isInstanceOf(IOException.class));
        verify(identity, times(1)).refresh(anyString());
    }

    @Test
    void aRefusedRefreshEndsTheSession() throws Exception {
        when(identity.refresh("refresh-1")).thenReturn(new IdentityClient.Answer(401, null, "not valid", null));
        clock.advance(Duration.ofMinutes(15));

        assertThatThrownBy(tokens::value).isInstanceOf(SessionExpired.class);
        assertThatThrownBy(tokens::value).isInstanceOf(SessionExpired.class);
        verify(identity, times(1)).refresh(anyString());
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
