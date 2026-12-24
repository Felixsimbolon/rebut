package io.github.felixsimbolon.rebut.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class WaitingRoomLotteryTest extends E2eTest {

    /** Far enough ahead for every early buyer to join, with room for the clocks of the host and the containers to differ. */
    private static final Duration UNTIL_OPEN = Duration.ofSeconds(15);

    private record Line(List<String> waiting, List<String> admitted) {
    }

    @Test
    void buyersWhoArriveBeforeTheSaleOpensAreDrawnAndLaterOnesStandBehindThem() {
        int early = 20;
        int late = 5;
        UUID eventId = Api.createCategory(100).eventId();
        Api.openRoom(eventId, Map.of("rate", 2, "tokenWindow", "120s", "abandonAfter", "120s",
                "opensAt", Instant.now().plus(UNTIL_OPEN).toString()));
        try {
            String run = UUID.randomUUID().toString().substring(0, 8);
            List<String> earlyBuyers = join(eventId, "early-" + run + "-", early, "LOBBY");
            JsonNode before = room(eventId);
            assertThat(before.path("lobby").asInt()).as("buyers in the lobby").isEqualTo(early);
            assertThat(before.path("drawn").asBoolean(true)).as("drawn before the sale opens").isFalse();

            await().atMost(UNTIL_OPEN.plusSeconds(30)).pollInterval(Duration.ofMillis(200))
                    .until(() -> room(eventId).path("drawn").asBoolean());
            List<String> lateBuyers = join(eventId, "late-" + run + "-", late, "WAITING");

            JsonNode drawn = room(eventId);
            assertThat(drawn.path("drawSeed").asString()).as("seed of the draw").matches("[0-9a-f]{32}");
            assertThat(drawn.path("lobbySize").asInt()).as("size of the drawn lobby").isEqualTo(early);
            assertThat(drawn.path("lobby").asInt()).as("lobby after the draw").isZero();

            Line line = line(eventId);
            List<String> earlyPlaces = new ArrayList<>(line.admitted());
            earlyPlaces.addAll(line.waiting().stream().filter(earlyBuyers::contains).toList());
            assertThat(earlyPlaces).as("every early buyer holds exactly one place").containsExactlyInAnyOrderElementsOf(earlyBuyers);
            List<String> earlyWaiting = line.waiting().stream().filter(earlyBuyers::contains).toList();
            assertThat(line.waiting()).as("the late buyers stand behind every early one, in the order they came")
                    .endsWith(lateBuyers.toArray(String[]::new));
            assertThat(earlyWaiting).as("early buyers still in line").hasSizeGreaterThan(5);
            assertThat(earlyWaiting).as("the draw is not the order of arrival")
                    .isNotEqualTo(earlyBuyers.stream().filter(earlyWaiting::contains).toList());

            List<String> everyone = new ArrayList<>(earlyBuyers);
            everyone.addAll(lateBuyers);
            awaitAdmitted(eventId, everyone);
            Map<String, Long> ticks = admissionTicks(eventId, everyone);
            assertThat(earlyWaiting.stream().map(ticks::get).toList()).as("admission follows the drawn places").isSorted();
            long lastEarly = earlyBuyers.stream().mapToLong(ticks::get).max().orElseThrow();
            long firstLate = lateBuyers.stream().mapToLong(ticks::get).min().orElseThrow();
            assertThat(firstLate).as("no late buyer is let in before the early ones").isGreaterThanOrEqualTo(lastEarly);
            summary("room lottery", "early=" + early + " late=" + late + " seed=" + drawn.path("drawSeed").asString());
        } finally {
            Api.closeRoom(eventId);
        }
    }

    private static List<String> join(UUID eventId, String prefix, int buyers, String expected) {
        List<String> joined = new ArrayList<>();
        for (int i = 0; i < buyers; i++) {
            String buyerId = prefix + i;
            assertThat(Api.join(eventId, buyerId).status()).as("join answer of %s", buyerId).isEqualTo(expected);
            joined.add(buyerId);
        }
        return joined;
    }

    private static JsonNode room(UUID eventId) {
        Api.Answer answer = Api.roomStatus(eventId);
        assertThat(answer.status()).as("room status: %s", answer.body()).isEqualTo(200);
        return Api.JSON.readTree(answer.body());
    }

    /** The line and the admitted buyers read in one script, so no tick can move anyone in between. */
    private static Line line(UUID eventId) {
        String script = "return table.concat(redis.call('ZRANGE',KEYS[1],0,-1),',') .. '|' .. "
                + "table.concat(redis.call('ZRANGE',KEYS[2],0,-1),',')";
        String[] halves = Stack.redisCli("EVAL", script, "2", "wr:queue:" + eventId, "wr:admitted:" + eventId)
                .strip().split("\\|", -1);
        return new Line(names(halves[0]), names(halves[1]));
    }

    private static List<String> names(String joined) {
        return joined.isEmpty() ? List.of() : Arrays.asList(joined.split(","));
    }

    /** Polling is also what keeps a place, so every buyer is asked about until all hold a token. */
    private static void awaitAdmitted(UUID eventId, List<String> buyers) {
        await().atMost(Duration.ofSeconds(90)).pollInterval(Duration.ofSeconds(1)).until(() -> {
            boolean all = true;
            for (String buyer : buyers) {
                String status = Api.queueStatus(eventId, buyer).status();
                assertThat(status).as("%s after the draw", buyer).isIn("WAITING", "ADMITTED");
                all &= status.equals("ADMITTED");
            }
            return all;
        });
    }

    /** The tick each buyer's admission token was made in. */
    private static Map<String, Long> admissionTicks(UUID eventId, List<String> buyers) {
        Map<String, Long> ticks = new HashMap<>();
        for (String buyer : buyers) {
            ticks.put(buyer, Long.parseLong(Stack.redisCli("HGET", "wr:token:" + eventId + ":" + buyer, "tick").strip()));
        }
        return ticks;
    }
}
