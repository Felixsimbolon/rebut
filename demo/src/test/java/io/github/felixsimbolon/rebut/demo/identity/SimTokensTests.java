package io.github.felixsimbolon.rebut.demo.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SimTokensTests {

    private final IdentityClient identity = mock(IdentityClient.class);
    private final TestClock clock = new TestClock();
    private final SimTokens tokens = new SimTokens(identity,
            new IdentityProperties("http://identity", Duration.ofMinutes(1)), clock);
    private final List<Integer> minted = new ArrayList<>();

    @BeforeEach
    void identityMints() throws Exception {
        when(identity.mint(any())).thenAnswer(call -> {
            Collection<String> subjects = call.getArgument(0);
            minted.add(subjects.size());
            Map<String, String> values = subjects.stream()
                    .collect(Collectors.toMap(subject -> subject, subject -> subject + "#" + minted.size()));
            return new IdentityClient.Minted(values, clock.instant().plus(Duration.ofMinutes(5)));
        });
    }

    @Test
    void aTokenIsReusedUntilShortlyBeforeItExpires() throws Exception {
        assertThat(tokens.of("rush-a").value()).isEqualTo("rush-a#1");
        clock.advance(Duration.ofSeconds(230));
        assertThat(tokens.token("rush-a")).isEqualTo("rush-a#1");

        clock.advance(Duration.ofSeconds(20));
        assertThat(tokens.token("rush-a")).isEqualTo("rush-a#2");
    }

    @Test
    void aRushsTokensAreFetchedInBatchesAhead() throws Exception {
        List<String> buyers = IntStream.range(0, 1200).mapToObj(i -> "rush-" + i).toList();

        tokens.prefetch(buyers);
        tokens.token("rush-0");
        tokens.token("rush-1199");

        assertThat(minted).containsExactly(500, 500, 200);
    }
}
