package io.github.felixsimbolon.rebut.gateway.waitingroom;

import io.lettuce.core.RedisCommandTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/**
 * Every Redis call of the waiting room. Keys all start with {@code wr:} so they cannot meet {@code inventory:} or the
 * rate limit's keys. A failed call is counted and surfaces as {@link RoomUnavailable}.
 */
@Component
class RoomStore {

    private static final Logger log = LoggerFactory.getLogger(RoomStore.class);

    enum State {
        LOBBY, WAITING, ADMITTED, SOLD_OUT, NOT_IN_QUEUE, CLOSED
    }

    /**
     * @param position    1 for the next buyer to be admitted; only set when waiting
     * @param first       ADMITTED: the first time this token was read; SOLD_OUT: the buyer was queued and is now removed
     * @param opensAtMs   LOBBY: when the draw is due
     * @param msUntilOpen LOBBY: how far off that is by Redis time, negative when the draw is about to run
     */
    record Entry(State state, long position, long rate, long abandonMs, boolean joined, String token,
            long expiresAtMs, boolean first, long opensAtMs, long msUntilOpen) {

        static Entry of(State state) {
            return new Entry(state, 0, 0, 0, false, null, 0, false, 0, 0);
        }
    }

    enum TokenCheck {
        ROOM_CLOSED, VALID, MISSING, INVALID
    }

    /**
     * @param lobby     buyers waiting for the draw
     * @param opensAtMs null for a room without a lottery
     * @param drawSeed  null until the draw has run, as are lobbySize and drawnAtMs
     */
    record RoomStatus(int rate, long tokenWindowMs, long abandonMs, long tickMs, long queued, long admitted,
            boolean soldOut, long lobby, Long opensAtMs, String drawSeed, Long lobbySize, Long drawnAtMs) {
    }

    /**
     * @param ran   false when another instance already admitted for this tick, or the room is closed or sold out
     * @param drawn size of the lobby drawn into the line in this tick, -1 when there was no draw
     */
    record AdmitResult(boolean ran, int admitted, int skipped, long queued, long drawn) {
        static final AdmitResult NOT_RUN = new AdmitResult(false, 0, 0, 0, -1);
    }

    private static final DefaultRedisScript<List> ENTER = script("enter");
    private static final DefaultRedisScript<String> CHECK = script("check", String.class);
    private static final DefaultRedisScript<List> ADMIT = script("admit");
    private static final DefaultRedisScript<Long> OPEN = script("open", Long.class);
    private static final DefaultRedisScript<Long> CLOSE = script("close", Long.class);
    private static final DefaultRedisScript<List> STATUS = script("status");
    private static final DefaultRedisScript<Long> SOLD_OUT = script("soldout", Long.class);

    private final StringRedisTemplate redis;
    private final RoomMetrics metrics;
    private final long warnIntervalNanos;
    private final AtomicLong nextWarnNanos = new AtomicLong(System.nanoTime());

    RoomStore(StringRedisTemplate redis, RoomMetrics metrics, WaitingRoomProperties properties) {
        this.redis = redis;
        this.metrics = metrics;
        this.warnIntervalNanos = properties.retryAfter().toNanos();
    }

    Entry enter(String eventId, String buyerId, boolean join) {
        List<?> reply = run(() -> redis.execute(ENTER,
                List.of(configKey(eventId), queueKey(eventId), seqKey(eventId), seenKey(eventId), soldOutKey(eventId),
                        lobbyKey(eventId)),
                buyerId, join ? "1" : "0", tokenPrefix(eventId)));
        State state = State.valueOf(text(reply, 0));
        return switch (state) {
            case LOBBY -> new Entry(state, 0, 0, number(reply, 3), number(reply, 4) == 1, null, 0, false,
                    number(reply, 1), number(reply, 2));
            case WAITING -> new Entry(state, number(reply, 1), number(reply, 3), number(reply, 4),
                    number(reply, 5) == 1, null, 0, false, 0, 0);
            case ADMITTED -> new Entry(state, 0, 0, 0, false, text(reply, 1), Long.parseLong(text(reply, 2)),
                    number(reply, 3) == 1, 0, 0);
            case SOLD_OUT -> new Entry(state, 0, 0, 0, false, null, 0, number(reply, 1) == 1, 0, 0);
            default -> Entry.of(state);
        };
    }

    TokenCheck checkToken(String eventId, String buyerId, String token) {
        return TokenCheck.valueOf(run(() -> redis.execute(CHECK,
                List.of(configKey(eventId), tokenPrefix(eventId) + buyerId), token)));
    }

    Optional<RoomStatus> status(String eventId) {
        List<?> reply = run(() -> redis.execute(STATUS, List.of(configKey(eventId), queueKey(eventId),
                admittedKey(eventId), soldOutKey(eventId), lobbyKey(eventId))));
        if (reply == null || reply.isEmpty()) {
            return Optional.empty();
        }
        Map<String, String> config = new HashMap<>();
        for (int i = 4; i + 1 < reply.size(); i += 2) {
            config.put(text(reply, i), text(reply, i + 1));
        }
        return Optional.of(new RoomStatus(Integer.parseInt(config.get("rate")),
                Long.parseLong(config.get("tokenWindowMs")), Long.parseLong(config.get("abandonMs")),
                Long.parseLong(config.get("tickMs")), number(reply, 0), number(reply, 1), number(reply, 2) == 1,
                number(reply, 3), optionalLong(config, "opensAtMs"), config.get("drawSeed"),
                optionalLong(config, "lobbySize"), optionalLong(config, "drawnAtMs")));
    }

    void open(String eventId, RoomSettings settings, Duration tick, List<String> categoryIds) {
        List<String> args = new ArrayList<>(List.of(eventId, Integer.toString(settings.rate()),
                Long.toString(settings.tokenWindow().toMillis()), Long.toString(settings.abandonAfter().toMillis()),
                Long.toString(tick.toMillis()),
                settings.opensAt() == null ? "" : Long.toString(settings.opensAt().toEpochMilli())));
        args.addAll(categoryIds);
        run(() -> redis.execute(OPEN, List.of(configKey(eventId), ROOMS, CATEGORIES), args.toArray()));
    }

    boolean close(String eventId) {
        Long closed = run(() -> redis.execute(CLOSE,
                List.of(configKey(eventId), ROOMS, CATEGORIES, queueKey(eventId), seenKey(eventId),
                        admittedKey(eventId), seqKey(eventId), soldOutKey(eventId), lobbyKey(eventId),
                        drawnLobbyKey(eventId)),
                eventId, tokenPrefix(eventId)));
        return closed != null && closed == 1;
    }

    /**
     * Admits for one room; {@code tokens} holds one fresh token per buyer that may be admitted in this tick, and
     * {@code drawSeed} is used only if this is the tick that draws the lobby.
     */
    AdmitResult admit(String eventId, List<String> tokens, int sweepLimit, String drawSeed) {
        List<Object> args = new ArrayList<>(List.of(tokenPrefix(eventId), tickLockPrefix(eventId),
                Integer.toString(sweepLimit), drawSeed));
        args.addAll(tokens);
        List<?> reply = run(() -> redis.execute(ADMIT,
                List.of(configKey(eventId), queueKey(eventId), seenKey(eventId), admittedKey(eventId),
                        soldOutKey(eventId), lobbyKey(eventId), drawnLobbyKey(eventId), seqKey(eventId)),
                args.toArray()));
        String outcome = text(reply, 0);
        return switch (outcome) {
            case "OK", "SOLD_OUT" -> new AdmitResult(true, (int) number(reply, 1), (int) number(reply, 2),
                    number(reply, 3), number(reply, 4));
            default -> AdmitResult.NOT_RUN;
        };
    }

    Set<String> openRooms() {
        Set<String> rooms = run(() -> redis.opsForSet().members(ROOMS));
        return rooms == null ? Set.of() : rooms;
    }

    Map<String, String> categoryMap() {
        Map<Object, Object> entries = run(() -> redis.opsForHash().entries(CATEGORIES));
        Map<String, String> map = new HashMap<>();
        entries.forEach((category, event) -> map.put((String) category, (String) event));
        return map;
    }

    /** True for the one caller that may read Inventory for this room in the current interval. */
    boolean claimSoldOutCheck(String eventId, Duration interval) {
        return Boolean.TRUE.equals(run(() -> redis.opsForValue()
                .setIfAbsent(soldCheckKey(eventId), "1", interval)));
    }

    void recordSoldOut(String eventId, boolean soldOut, Duration flagLifetime, List<String> categoryIds) {
        List<String> args = new ArrayList<>(List.of(eventId, soldOut ? "1" : "0",
                Long.toString(flagLifetime.toMillis())));
        args.addAll(categoryIds);
        run(() -> redis.execute(SOLD_OUT, List.of(configKey(eventId), CATEGORIES, soldOutKey(eventId)),
                args.toArray()));
    }

    private <T> T run(Supplier<T> call) {
        try {
            return call.get();
        } catch (RuntimeException e) {
            metrics.redisFailure();
            if (isCommandTimeout(e)) {
                metrics.redisTimeout();
            }
            long now = System.nanoTime();
            long next = nextWarnNanos.get();
            if (now - next >= 0 && nextWarnNanos.compareAndSet(next, now + warnIntervalNanos)) {
                log.warn("Waiting room store failed: {}", e.toString());
            }
            throw new RoomUnavailable(e);
        }
    }

    /** A command that sat past the timeout, as opposed to a refused or lost connection. */
    private static boolean isCommandTimeout(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof QueryTimeoutException || t instanceof RedisCommandTimeoutException) {
                return true;
            }
        }
        return false;
    }

    private static final String ROOMS = "wr:rooms";
    private static final String CATEGORIES = "wr:categories";

    private static String configKey(String eventId) {
        return "wr:config:" + eventId;
    }

    private static String queueKey(String eventId) {
        return "wr:queue:" + eventId;
    }

    private static String seqKey(String eventId) {
        return "wr:seq:" + eventId;
    }

    private static String seenKey(String eventId) {
        return "wr:seen:" + eventId;
    }

    private static String admittedKey(String eventId) {
        return "wr:admitted:" + eventId;
    }

    private static String lobbyKey(String eventId) {
        return "wr:lobby:" + eventId;
    }

    /** The members of the last draw, kept until the room closes so the draw can be redone from its seed. */
    private static String drawnLobbyKey(String eventId) {
        return "wr:drawn:" + eventId;
    }

    private static String soldOutKey(String eventId) {
        return "wr:soldout:" + eventId;
    }

    private static String soldCheckKey(String eventId) {
        return "wr:soldcheck:" + eventId;
    }

    private static String tokenPrefix(String eventId) {
        return "wr:token:" + eventId + ":";
    }

    private static String tickLockPrefix(String eventId) {
        return "wr:tick:" + eventId + ":";
    }

    private static Long optionalLong(Map<String, String> config, String field) {
        String value = config.get(field);
        return value == null ? null : Long.valueOf(value);
    }

    private static String text(List<?> reply, int index) {
        return String.valueOf(reply.get(index));
    }

    private static long number(List<?> reply, int index) {
        return ((Number) reply.get(index)).longValue();
    }

    @SuppressWarnings("rawtypes")
    private static DefaultRedisScript<List> script(String name) {
        return script(name, List.class);
    }

    private static <T> DefaultRedisScript<T> script(String name, Class<T> resultType) {
        DefaultRedisScript<T> script = new DefaultRedisScript<>();
        script.setLocation(new ClassPathResource("waitingroom/" + name + ".lua"));
        script.setResultType(resultType);
        return script;
    }
}

