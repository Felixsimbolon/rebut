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
     * @param adaptive  null for a room with a fixed rate
     * @param lastP95Ms p95 and error share of the last window that was judged, null before the first
     */
    record RoomStatus(int rate, long tokenWindowMs, long abandonMs, long tickMs, long queued, long admitted,
            boolean soldOut, long lobby, Long opensAtMs, String drawSeed, Long lobbySize, Long drawnAtMs,
            RoomSettings.Adaptive adaptive, Long lastP95Ms, Double lastErrorShare, Long lastAdjustAtMs,
            String lastDirection) {
    }

    record ClaimedWindow(long startMs, OrderWindow window) {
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
    private static final DefaultRedisScript<Long> HEALTH_ADD = script("health-add", Long.class);
    private static final DefaultRedisScript<List> HEALTH_CLAIM = script("health-claim");
    private static final DefaultRedisScript<Long> ADJUST = script("adjust", Long.class);
    /** A window is read one window after it ends; the rest of the lifetime is slack for a late reader. */
    private static final int HEALTH_WINDOWS_KEPT = 4;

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
                optionalLong(config, "lobbySize"), optionalLong(config, "drawnAtMs"), adaptive(config),
                optionalLong(config, "lastP95Ms"),
                config.containsKey("lastErrorShare") ? Double.valueOf(config.get("lastErrorShare")) : null,
                optionalLong(config, "lastAdjustAtMs"), config.get("lastDirection")));
    }

    private static RoomSettings.Adaptive adaptive(Map<String, String> config) {
        if (!"ADAPTIVE".equals(config.get("mode"))) {
            return null;
        }
        return new RoomSettings.Adaptive(Integer.parseInt(config.get("minRate")),
                Integer.parseInt(config.get("maxRate")), Duration.ofMillis(Long.parseLong(config.get("targetP95Ms"))),
                Double.parseDouble(config.get("maxErrorShare")));
    }

    void open(String eventId, RoomSettings settings, Duration tick, List<String> categoryIds) {
        List<String> args = new ArrayList<>(List.of(eventId, Integer.toString(settings.rate()),
                Long.toString(settings.tokenWindow().toMillis()), Long.toString(settings.abandonAfter().toMillis()),
                Long.toString(tick.toMillis()),
                settings.opensAt() == null ? "" : Long.toString(settings.opensAt().toEpochMilli())));
        RoomSettings.Adaptive adaptive = settings.adaptive();
        args.addAll(adaptive == null
                ? List.of("FIXED", "", "", "", "")
                : List.of("ADAPTIVE", Integer.toString(adaptive.minRate()), Integer.toString(adaptive.maxRate()),
                        Long.toString(adaptive.targetP95().toMillis()), Double.toString(adaptive.maxErrorShare())));
        args.addAll(categoryIds);
        run(() -> redis.execute(OPEN, List.of(configKey(eventId), ROOMS, CATEGORIES), args.toArray()));
    }

    boolean close(String eventId) {
        Long closed = run(() -> redis.execute(CLOSE,
                List.of(configKey(eventId), ROOMS, CATEGORIES, queueKey(eventId), seenKey(eventId),
                        admittedKey(eventId), seqKey(eventId), soldOutKey(eventId), lobbyKey(eventId),
                        drawnLobbyKey(eventId), adjustKey(eventId)),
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

    /**
     * Adds what one instance saw of Order to the current window. A failure is thrown as it is, not counted as a room
     * failure: no buyer waits on this call.
     */
    void addHealth(OrderWindow seen, Duration window) {
        List<String> args = new ArrayList<>(List.of(HEALTH_PREFIX, Long.toString(window.toMillis()),
                Long.toString(window.toMillis() * HEALTH_WINDOWS_KEPT)));
        seen.fields().forEach((field, count) -> {
            args.add(field);
            args.add(Long.toString(count));
        });
        redis.execute(HEALTH_ADD, List.of(), args.toArray());
    }

    /** The last complete window, for the one caller per interval that may move the room's rate. */
    Optional<ClaimedWindow> claimAdjustment(String eventId, Duration interval, Duration window) {
        List<?> reply = run(() -> redis.execute(HEALTH_CLAIM, List.of(configKey(eventId), adjustKey(eventId)),
                Long.toString(interval.toMillis()), Long.toString(window.toMillis()), HEALTH_PREFIX));
        if (reply == null || reply.isEmpty()) {
            return Optional.empty();
        }
        Map<String, String> fields = new HashMap<>();
        for (int i = 1; i + 1 < reply.size(); i += 2) {
            fields.put(text(reply, i), text(reply, i + 1));
        }
        return Optional.of(new ClaimedWindow(Long.parseLong(text(reply, 0)), OrderWindow.of(fields)));
    }

    /** False when the room was changed or closed since its rate was read, so nothing was stored. */
    boolean recordAdjustment(String eventId, int fromRate, Aimd.Decision decision, OrderWindow window,
            long windowStartMs) {
        Long stored = run(() -> redis.execute(ADJUST, List.of(configKey(eventId)), Integer.toString(fromRate),
                Integer.toString(decision.rate()), Long.toString(windowStartMs), Long.toString(window.p95Ms()),
                Double.toString(window.errorShare()), decision.direction().name()));
        return stored != null && stored == 1;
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
    private static final String HEALTH_PREFIX = "wr:health:";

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

    private static String adjustKey(String eventId) {
        return "wr:adjust:" + eventId;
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

