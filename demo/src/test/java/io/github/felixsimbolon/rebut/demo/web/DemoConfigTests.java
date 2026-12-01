package io.github.felixsimbolon.rebut.demo.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.felixsimbolon.rebut.demo.DemoProperties;
import io.github.felixsimbolon.rebut.demo.docker.Containers;
import io.github.felixsimbolon.rebut.demo.rush.EventLog;
import io.github.felixsimbolon.rebut.demo.rush.RushDriver;
import io.github.felixsimbolon.rebut.demo.stream.SnapshotHub;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** How long the page follows a paid order is the server follower's limit, so the two stop together. */
class DemoConfigTests {

    private final DemoProperties props = new DemoProperties(null, null, null, null, Map.of(), null, null, null,
            Duration.ofMinutes(10), Duration.ofSeconds(15), Duration.ofMillis(500), Duration.ofSeconds(20),
            new DemoProperties.Limits(5000, 2000, 100, 120, 500), new DemoProperties.Defaults(200, 60, 5, true, 20, 10), 4);

    @Test
    void theFollowLimitIsTheHoldPlusMarginPlusTwoMinutes() {
        assertThat(props.followLimit()).isEqualTo(Duration.ofMinutes(12).plusSeconds(15));
    }

    @Test
    void theConfigEndpointGivesThePageThatLimitInSeconds() throws Exception {
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new DemoController(props, mock(RushDriver.class),
                mock(Containers.class), mock(SnapshotHub.class), new EventLog())).build();

        mvc.perform(get("/api/config"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.followSeconds").value(735))
                .andExpect(jsonPath("$.maxTicketsPerOrder").value(4));
    }
}
