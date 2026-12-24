package io.github.felixsimbolon.rebut.gateway.waitingroom;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;

/**
 * The draw that turns a lobby into a line, in Java. The gateway itself draws inside {@code admit.lua}, in one atomic
 * step; this is the same algorithm so a finished draw can be checked from its seed and its lobby.
 */
public final class LotteryDraw {

    private static final HexFormat HEX = HexFormat.of();

    private LotteryDraw() {
    }

    static String newSeed(SecureRandom random) {
        byte[] bytes = new byte[16];
        random.nextBytes(bytes);
        // xorshift never leaves the all-zero state.
        bytes[15] |= 1;
        return HEX.formatHex(bytes);
    }

    /** What is published when the opening time is set, before anyone knows who will be in the lobby. */
    public static String commitment(String seed) {
        return sha256(seed);
    }

    /** Lower case hex, of the UTF-8 bytes. A buyer appears in the public draw as this of their id. */
    public static String sha256(String text) {
        try {
            return HEX.formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Every Java runtime has SHA-256", e);
        }
    }

    /**
     * The order the lobby is let into the line, first place first.
     *
     * @param lobby the {@link #sha256} of each buyer id that was in the lobby, in any order
     * @param seed  32 hex digits, as the draw reveals it
     */
    public static List<String> order(Collection<String> lobby, String seed) {
        List<String> buyers = new ArrayList<>(lobby);
        // Hex digits sort the same here and in Redis.
        Collections.sort(buyers);
        Xorshift128 random = new Xorshift128(seed);
        for (int i = buyers.size(); i > 1; i--) {
            int j = (int) (random.next() % i);
            buyers.set(j, buyers.set(i - 1, buyers.get(j)));
        }
        return buyers;
    }

    private static final class Xorshift128 {

        private int x;
        private int y;
        private int z;
        private int w;

        Xorshift128(String seed) {
            x = Integer.parseUnsignedInt(seed, 0, 8, 16);
            y = Integer.parseUnsignedInt(seed, 8, 16, 16);
            z = Integer.parseUnsignedInt(seed, 16, 24, 16);
            w = Integer.parseUnsignedInt(seed, 24, 32, 16);
        }

        long next() {
            int t = x ^ (x << 11);
            x = y;
            y = z;
            z = w;
            w = w ^ (w >>> 19) ^ t ^ (t >>> 8);
            return Integer.toUnsignedLong(w);
        }
    }
}
