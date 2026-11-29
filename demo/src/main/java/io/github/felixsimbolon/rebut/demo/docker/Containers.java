package io.github.felixsimbolon.rebut.demo.docker;

import io.github.felixsimbolon.rebut.demo.DemoProperties;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Kills and starts the containers of a few compose services. The page asks for a service name, never a container
 * id, and only names on {@link #ALLOWED} are accepted, because the Docker socket would let this process touch
 * anything on the host.
 */
@Component
public class Containers {

    public static final List<String> ALLOWED =
            List.of("order-service", "inventory-service", "payment-service", "notification-service", "redis");

    private static final String SERVICE_LABEL = "com.docker.compose.service";
    private static final String PROJECT_LABEL = "com.docker.compose.project";

    /** {@code state} is what Docker reports (running, exited, ...), or "missing" when no container has that label. */
    public record ServiceState(String name, String state) {
    }

    public static class NotAllowed extends IllegalArgumentException {

        NotAllowed(String name) {
            super("'" + name + "' is not one of " + ALLOWED);
        }
    }

    private final DockerSocket docker;
    private final String project;
    private final JsonMapper json;

    @Autowired
    public Containers(DemoProperties properties, JsonMapper json) {
        this(new DockerSocket(properties.dockerSocket(), properties.dockerTimeout()), properties.composeProject(), json);
    }

    public Containers(DockerSocket docker, String project, JsonMapper json) {
        this.docker = docker;
        this.project = project;
        this.json = json;
    }

    /** SIGKILL, like the e2e tests: no graceful shutdown. */
    public void kill(String service) throws IOException {
        String id = containerId(allowed(service));
        expect(docker.send("POST", "/containers/" + id + "/kill?signal=SIGKILL"), 204, "kill " + service);
    }

    public void start(String service) throws IOException {
        String id = containerId(allowed(service));
        DockerSocket.Reply reply = docker.send("POST", "/containers/" + id + "/start");
        // 304 means it was already running.
        if (reply.status() != 304) {
            expect(reply, 204, "start " + service);
        }
    }

    /** One call for all allowed services, in the order of {@link #ALLOWED}. */
    public List<ServiceState> states() throws IOException {
        DockerSocket.Reply reply = docker.send("GET", "/containers/json?all=true&filters="
                + encode("{\"label\":[\"" + PROJECT_LABEL + "=" + project + "\"]}"));
        expect(reply, 200, "list containers");
        Map<String, String> byService = new LinkedHashMap<>();
        for (JsonNode container : json.readTree(reply.body())) {
            String service = container.path("Labels").path(SERVICE_LABEL).asString("");
            byService.put(service, container.path("State").asString("unknown"));
        }
        return ALLOWED.stream().map(name -> new ServiceState(name, byService.getOrDefault(name, "missing"))).toList();
    }

    private String allowed(String service) {
        if (service == null || !ALLOWED.contains(service)) {
            throw new NotAllowed(service);
        }
        return service;
    }

    private String containerId(String service) throws IOException {
        DockerSocket.Reply reply = docker.send("GET", "/containers/json?all=true&filters="
                + encode("{\"label\":[\"" + SERVICE_LABEL + "=" + service + "\",\"" + PROJECT_LABEL + "=" + project + "\"]}"));
        expect(reply, 200, "find " + service);
        JsonNode containers = json.readTree(reply.body());
        if (containers.size() != 1) {
            throw new IOException("Expected one container for " + service + " in project " + project + ", found " + containers.size());
        }
        return containers.get(0).path("Id").asString();
    }

    private static void expect(DockerSocket.Reply reply, int status, String what) throws IOException {
        if (reply.status() != status) {
            throw new IOException("Docker could not " + what + ": " + reply.status() + " " + reply.body().strip());
        }
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
