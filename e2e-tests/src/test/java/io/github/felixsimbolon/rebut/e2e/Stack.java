package io.github.felixsimbolon.rebut.e2e;

import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/** Drives the already running compose stack. */
final class Stack {

    /** Buyer traffic goes through here. Everything below is a direct port the e2e override opens. */
    static final String GATEWAY = "http://localhost:8080";
    /** The gateway's health and metrics are not on its public port; the e2e override publishes this one. */
    static final String GATEWAY_MANAGEMENT = "http://localhost:9081";
    static final String INVENTORY = "http://localhost:8081";
    static final String ORDER = "http://localhost:8082";
    static final String PAYMENT = "http://localhost:8083";
    static final String NOTIFICATION = "http://localhost:8084";
    static final String BANK = "http://localhost:8090";

    // Surefire runs with the module directory as working directory, and the compose files sit one level up.
    private static final Path REPO_ROOT = Path.of("").toAbsolutePath().getParent();

    private Stack() {
    }

    static String compose(String... args) {
        List<String> command = new ArrayList<>(List.of("docker", "compose",
                "-f", "docker-compose.yml", "-f", "docker-compose.e2e.yml"));
        command.addAll(List.of(args));
        try {
            Process process = new ProcessBuilder(command)
                    .directory(REPO_ROOT.toFile())
                    .redirectErrorStream(true)
                    .start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            int exit = process.waitFor();
            if (exit != 0) {
                throw new AssertionError("'" + String.join(" ", command) + "' exited with " + exit + ":\n" + output);
            }
            return output;
        } catch (IOException e) {
            throw new AssertionError("Could not run " + command, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted while running " + command, e);
        }
    }

    static void kill(String service) {
        compose("kill", service);
    }

    static void start(String service) {
        compose("start", service);
    }

    static void awaitRedis() {
        await().atMost(Duration.ofSeconds(60)).pollInterval(Duration.ofSeconds(1)).until(() -> {
            try {
                return compose("exec", "-T", "redis", "redis-cli", "ping").contains("PONG");
            } catch (AssertionError e) {
                return false;
            }
        });
    }

    static void awaitHealthy(String baseUrl) {
        await().atMost(Duration.ofSeconds(180)).pollInterval(Duration.ofSeconds(1))
                .until(() -> isUp(baseUrl));
    }

    private static boolean isUp(String baseUrl) {
        try {
            HttpResponse<String> response = Api.http().send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/actuator/health"))
                            .timeout(Duration.ofSeconds(3)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            return response.statusCode() == 200 && "UP".equals(Api.JSON.readTree(response.body()).path("status").asString());
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted while waiting for " + baseUrl, e);
        }
    }
}
