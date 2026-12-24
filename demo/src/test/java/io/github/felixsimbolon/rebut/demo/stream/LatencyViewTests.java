package io.github.felixsimbolon.rebut.demo.stream;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.felixsimbolon.rebut.demo.rush.RushRequest;
import io.github.felixsimbolon.rebut.demo.rush.RushRun;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class LatencyViewTests {

    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void anIdleSnapshotHasLatencyWithZeroCountsAndNulls() {
        JsonNode latency = json.readTree(json.writeValueAsString(SnapshotHub.latencyView(null)));

        assertThat(latency.path("buyers").path("count").asLong()).isZero();
        assertThat(latency.path("bots").path("count").asLong()).isZero();
        for (String group : List.of("buyers", "bots")) {
            assertThat(latency.path(group).propertyNames()).containsExactlyInAnyOrder("count", "p50", "p95", "max");
            assertThat(latency.path(group).path("p50").isNull()).isTrue();
            assertThat(latency.path(group).path("p95").isNull()).isTrue();
            assertThat(latency.path(group).path("max").isNull()).isTrue();
        }
    }

    @Test
    void aRushShowsBuyersAndBotsApartAsWholeMilliseconds() {
        RushRun run = new RushRun("r1", UUID.randomUUID(), new RushRequest(10, 60, 1, false, 1, 1), List.of());
        run.buyerLatency.record(40_000_000L);
        run.buyerLatency.record(10_000_000L);
        run.botLatency.record(5_000_000L);

        JsonNode latency = json.readTree(json.writeValueAsString(SnapshotHub.latencyView(run)));

        assertThat(latency.path("buyers").path("count").asLong()).isEqualTo(2);
        assertThat(latency.path("buyers").path("max").asLong()).isEqualTo(40);
        assertThat(latency.path("bots").path("count").asLong()).isEqualTo(1);
        assertThat(latency.path("bots").path("p50").asLong()).isEqualTo(5);
    }

    @Test
    void theSnapshotRecordCarriesLatencyUnderThatName() {
        JsonNode snapshot = json.readTree(json.writeValueAsString(new Snapshot(0, null, null, null, null, null, null, null,
                List.of(), List.of(), SnapshotHub.latencyView(null), null)));

        assertThat(snapshot.has("latency")).isTrue();
        assertThat(snapshot.path("latency").propertyNames()).containsExactlyInAnyOrder("buyers", "bots");
    }
}
