package io.github.felixsimbolon.rebut.gateway.waitingroom;

import static org.assertj.core.api.Assertions.assertThat;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class LotteryDrawTest {

    private static final String SEED = "9f86d081884c7d659a2feaa0c55ad015";
    private static final List<String> LOBBY = IntStream.range(0, 50).mapToObj(i -> "buyer-" + i).toList();

    /** The expected line is what admit.lua produced for this seed, so a change to either side shows up here. */
    @Test
    void theOrderIsTheOneTheScriptDraws() {
        List<String> lobby = List.of("alice", "bob", "carol", "dewi", "eka", "farid", "gita", "hana");

        assertThat(LotteryDraw.order(lobby, SEED))
                .containsExactly("alice", "dewi", "farid", "gita", "eka", "carol", "bob", "hana");
    }

    /** The expected digest was computed outside Java, over the seed's 32 characters and not the 16 bytes they spell. */
    @Test
    void theCommitmentIsTheSha256OfTheSeedsHexDigits() {
        assertThat(LotteryDraw.commitment(SEED))
                .isEqualTo("67212462231402852f818d095bb0c2bf1f422ede8b9025878ff2a89fc383f6ef");
    }

    @Test
    void theSameSeedGivesTheSameOrderHoweverTheLobbyIsListed() {
        List<String> shuffled = new ArrayList<>(LOBBY);
        Collections.shuffle(shuffled, new Random(1));

        assertThat(LotteryDraw.order(shuffled, SEED)).isEqualTo(LotteryDraw.order(LOBBY, SEED));
    }

    @Test
    void theDrawIsAPermutationOfTheLobby() {
        List<String> order = LotteryDraw.order(LOBBY, SEED);

        assertThat(order).containsExactlyInAnyOrderElementsOf(LOBBY).isNotEqualTo(LOBBY);
    }

    @Test
    void anotherSeedGivesAnotherOrder() {
        assertThat(LotteryDraw.order(LOBBY, "00000000000000000000000000000001"))
                .isNotEqualTo(LotteryDraw.order(LOBBY, SEED));
    }

    @Test
    void aLobbyOfNoneOrOneNeedsNoDraw() {
        assertThat(LotteryDraw.order(List.of(), SEED)).isEmpty();
        assertThat(LotteryDraw.order(List.of("only"), SEED)).containsExactly("only");
    }

    @Test
    void aNewSeedIs32HexDigits() {
        SecureRandom random = new SecureRandom();

        assertThat(LotteryDraw.newSeed(random)).matches("[0-9a-f]{32}").isNotEqualTo(LotteryDraw.newSeed(random));
    }
}
