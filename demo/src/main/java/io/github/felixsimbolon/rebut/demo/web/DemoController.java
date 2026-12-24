package io.github.felixsimbolon.rebut.demo.web;

import io.github.felixsimbolon.rebut.demo.DemoProperties;
import io.github.felixsimbolon.rebut.demo.docker.Containers;
import io.github.felixsimbolon.rebut.demo.rush.EventLog;
import io.github.felixsimbolon.rebut.demo.rush.RushDriver;
import io.github.felixsimbolon.rebut.demo.rush.RushRequest;
import io.github.felixsimbolon.rebut.demo.rush.RushRun;
import io.github.felixsimbolon.rebut.demo.stream.SnapshotHub;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
class DemoController {

    private final DemoProperties props;
    private final RushDriver driver;
    private final Containers containers;
    private final SnapshotHub hub;
    private final EventLog log;

    DemoController(DemoProperties props, RushDriver driver, Containers containers, SnapshotHub hub, EventLog log) {
        this.props = props;
        this.driver = driver;
        this.containers = containers;
        this.hub = hub;
        this.log = log;
    }

    /** What the form starts with and the largest values it may send. */
    @GetMapping("/api/config")
    Map<String, Object> config() {
        return Map.of("defaults", props.defaults(), "limits", props.limits(), "services", Containers.ALLOWED,
                "maxTicketsPerOrder", props.maxTicketsPerOrder(), "followSeconds", props.followLimit().toSeconds());
    }

    @PostMapping("/api/rush")
    @ResponseStatus(HttpStatus.ACCEPTED)
    Map<String, String> startRush(@RequestBody(required = false) RushRequest request) {
        try {
            RushRun run = driver.start(request == null ? new RushRequest(null, null, null, null, null, null, null) : request);
            return Map.of("id", run.id, "eventId", run.eventId.toString());
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        } catch (IllegalStateException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, e.getMessage());
        } catch (IOException e) {
            log.add("error", "The rush could not start: " + e.getMessage());
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "The rush could not start: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Interrupted");
        }
    }

    @PostMapping("/api/rush/stop")
    Map<String, Boolean> stop() {
        return Map.of("stopped", driver.stop());
    }

    @GetMapping("/api/services")
    List<Containers.ServiceState> services() {
        try {
            return containers.states();
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Docker did not answer: " + e.getMessage());
        }
    }

    @PostMapping("/api/services/{name}/kill")
    Map<String, String> kill(@PathVariable String name) {
        try {
            containers.kill(name);
            log.add("service", name + " killed with SIGKILL.");
            return Map.of("service", name, "action", "killed");
        } catch (Containers.NotAllowed e) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, e.getMessage());
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, e.getMessage());
        }
    }

    @PostMapping("/api/services/{name}/start")
    Map<String, String> startService(@PathVariable String name) {
        try {
            containers.start(name);
            log.add("service", name + " started.");
            return Map.of("service", name, "action", "started");
        } catch (Containers.NotAllowed e) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, e.getMessage());
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, e.getMessage());
        }
    }

    @GetMapping(value = "/api/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    SseEmitter stream() {
        return hub.subscribe();
    }

    @GetMapping(value = "/api/snapshot", produces = MediaType.APPLICATION_JSON_VALUE)
    String snapshot() {
        return hub.current();
    }
}
