package io.github.felixsimbolon.rebut.demo.docker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class ContainersTests {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static String listOf(String service) {
        return "[{\"Id\":\"abc123\",\"State\":\"running\",\"Labels\":{\"com.docker.compose.service\":\"" + service + "\"}}]";
    }

    private static String answer(String requestLine) {
        if (requestLine.startsWith("GET /containers/json")) {
            return FakeDocker.json(200, listOf("order-service"));
        }
        return FakeDocker.noContent();
    }

    @Test
    void killFindsTheContainerByItsComposeLabelsAndSendsSigkill() throws IOException {
        try (FakeDocker docker = new FakeDocker(ContainersTests::answer)) {
            new Containers(new DockerSocket(docker.socketPath()), "rebut", JSON).kill("order-service");

            List<String> requests = docker.requests();
            assertThat(requests).hasSize(2);
            assertThat(requests.get(0)).startsWith("GET /containers/json?all=true&filters=").endsWith(" HTTP/1.1");
            String filters = URLDecoder.decode(requests.get(0).split("filters=")[1].replace(" HTTP/1.1", ""), StandardCharsets.UTF_8);
            assertThat(filters).isEqualTo("{\"label\":[\"com.docker.compose.service=order-service\",\"com.docker.compose.project=rebut\"]}");
            assertThat(requests.get(1)).isEqualTo("POST /containers/abc123/kill?signal=SIGKILL HTTP/1.1");
        }
    }

    @Test
    void startPostsToTheContainerFoundByLabel() throws IOException {
        try (FakeDocker docker = new FakeDocker(ContainersTests::answer)) {
            new Containers(new DockerSocket(docker.socketPath()), "rebut", JSON).start("order-service");

            assertThat(docker.requests().get(1)).isEqualTo("POST /containers/abc123/start HTTP/1.1");
        }
    }

    @Test
    void aServiceOutsideTheAllowlistIsRefusedBeforeAnyRequestIsSent() throws IOException {
        try (FakeDocker docker = new FakeDocker(ContainersTests::answer)) {
            Containers containers = new Containers(new DockerSocket(docker.socketPath()), "rebut", JSON);

            for (String name : List.of("postgres", "kafka", "gateway", "fake-bank", "demo", "", "../order-service", "abc123")) {
                assertThatThrownBy(() -> containers.kill(name)).isInstanceOf(Containers.NotAllowed.class);
                assertThatThrownBy(() -> containers.start(name)).isInstanceOf(Containers.NotAllowed.class);
            }
            assertThatThrownBy(() -> containers.kill(null)).isInstanceOf(Containers.NotAllowed.class);
            assertThat(docker.requests()).isEmpty();
        }
    }

    @Test
    void everyAllowedServiceIsAccepted() {
        assertThat(Containers.ALLOWED).containsExactly(
                "order-service", "inventory-service", "payment-service", "notification-service", "redis");
    }

    @Test
    void killingFailsWhenNoOrManyContainersMatch() throws IOException {
        try (FakeDocker docker = new FakeDocker(line -> FakeDocker.json(200, "[]"))) {
            assertThatThrownBy(() -> new Containers(new DockerSocket(docker.socketPath()), "rebut", JSON).kill("redis"))
                    .isInstanceOf(IOException.class).hasMessageContaining("found 0");
        }
    }

    @Test
    void aReplyThatNeverComesEndsInAnErrorAfterTheTimeout() throws IOException {
        try (FakeDocker docker = new FakeDocker(line -> {
            try {
                Thread.sleep(5_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return FakeDocker.noContent();
        })) {
            DockerSocket socket = new DockerSocket(docker.socketPath(), java.time.Duration.ofMillis(300));
            assertThatThrownBy(() -> socket.send("GET", "/containers/json")).isInstanceOf(IOException.class)
                    .hasMessageContaining("did not finish");
        }
    }

    @Test
    void anErrorFromDockerIsReported() throws IOException {
        try (FakeDocker docker = new FakeDocker(line -> line.startsWith("GET")
                ? FakeDocker.json(200, listOf("redis")) : FakeDocker.json(409, "{\"message\":\"container is not running\"}"))) {
            assertThatThrownBy(() -> new Containers(new DockerSocket(docker.socketPath()), "rebut", JSON).kill("redis"))
                    .isInstanceOf(IOException.class).hasMessageContaining("409").hasMessageContaining("not running");
        }
    }

    @Test
    void startingARunningContainerIsNotAnError() throws IOException {
        try (FakeDocker docker = new FakeDocker(line -> line.startsWith("GET")
                ? FakeDocker.json(200, listOf("redis")) : "HTTP/1.1 304 Not Modified\r\nConnection: close\r\n\r\n")) {
            new Containers(new DockerSocket(docker.socketPath()), "rebut", JSON).start("redis");
        }
    }

    @Test
    void statesListsTheAllowedServicesAndMarksMissingOnes() throws IOException {
        String body = "[{\"Id\":\"a\",\"State\":\"exited\",\"Labels\":{\"com.docker.compose.service\":\"order-service\"}},"
                + "{\"Id\":\"b\",\"State\":\"running\",\"Labels\":{\"com.docker.compose.service\":\"postgres\"}}]";
        try (FakeDocker docker = new FakeDocker(line -> FakeDocker.chunked(body))) {
            List<Containers.ServiceState> states = new Containers(new DockerSocket(docker.socketPath()), "rebut", JSON).states();

            assertThat(states).extracting(Containers.ServiceState::name).containsExactlyElementsOf(Containers.ALLOWED);
            assertThat(states).filteredOn(s -> s.name().equals("order-service")).extracting(Containers.ServiceState::state)
                    .containsExactly("exited");
            assertThat(states).filteredOn(s -> s.name().equals("redis")).extracting(Containers.ServiceState::state)
                    .containsExactly("missing");
        }
    }
}
