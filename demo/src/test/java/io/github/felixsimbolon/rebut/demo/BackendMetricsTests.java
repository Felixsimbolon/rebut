package io.github.felixsimbolon.rebut.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** With two instances of a service the demo reads both and shows one number. */
class BackendMetricsTests {

    private final List<HttpServer> servers = new ArrayList<>();
    private final Backend backend = new Backend(null, new Upstream(), JsonMapper.builder().build());

    @AfterEach
    void stop() {
        servers.forEach(server -> server.stop(0));
    }

    private String instance(int status, String page) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/actuator/prometheus", exchange -> {
            byte[] body = page.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, body.length);
            try (var out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        servers.add(server);
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @Test
    void addsUpTheCountersOfBothInstances() throws Exception {
        String first = instance(200, "holds_total{outcome=\"held\",replica=\"1\"} 3.0");
        String second = instance(200, "holds_total{outcome=\"held\",replica=\"2\"} 4.0\n");

        assertThat(backend.metrics(first + "," + second).sum("holds_total", "outcome=\"held\"")).isEqualTo(7);
    }

    @Test
    void leavesOutAnInstanceThatDoesNotAnswerAndFailsOnlyWhenNoneDoes() throws Exception {
        String up = instance(200, "holds_total 3.0\n");
        String broken = instance(500, "");

        assertThat(backend.metrics(broken + "," + up).sum("holds_total")).isEqualTo(3);
        assertThatThrownBy(() -> backend.metrics(broken)).isInstanceOf(IOException.class);
    }
}
