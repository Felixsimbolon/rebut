package io.github.felixsimbolon.rebut.e2e;

import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Drives the already running compose stack. */
public final class Stack {

    /** Buyer traffic goes through here. Everything below is a direct port the e2e override opens. */
    public static final String GATEWAY = url("gatewayUrl", "REBUT_GATEWAY_URL", "http://localhost:8080");
    /** The gateway's health and metrics are not on its public port; the e2e override publishes this one. */
    public static final String GATEWAY_MANAGEMENT = url("gatewayManagementUrl", "REBUT_GATEWAY_MANAGEMENT_URL", "http://localhost:9081");
    public static final String INVENTORY = url("inventoryUrl", "REBUT_INVENTORY_URL", "http://localhost:8081");
    public static final String ORDER = url("orderUrl", "REBUT_ORDER_URL", "http://localhost:8082");
    public static final String PAYMENT = url("paymentUrl", "REBUT_PAYMENT_URL", "http://localhost:8083");
    public static final String NOTIFICATION = url("notificationUrl", "REBUT_NOTIFICATION_URL", "http://localhost:8084");
    public static final String BANK = url("bankUrl", "REBUT_BANK_URL", "http://localhost:8090");
    /** For its health and the key rotation; buyer traffic reaches it through the gateway. */
    public static final String IDENTITY_MANAGEMENT = url("identityManagementUrl", "REBUT_IDENTITY_MANAGEMENT_URL", "http://localhost:9086");
    /** Only exists when the stack was started with the demo profile. */
    public static final String DEMO = url("demoUrl", "REBUT_DEMO_URL", "http://localhost:8085");

    // Surefire runs with the module directory as working directory, and the compose files sit one level up.
    private static final Path REPO_ROOT = Path.of("").toAbsolutePath().getParent();

    private Stack() {
    }

    /** A system property wins over the environment variable, so one run can aim at another host without touching the shell. */
    private static String url(String property, String variable, String fallback) {
        String value = System.getProperty("rebut." + property);
        if (value == null || value.isBlank()) {
            value = System.getenv(variable);
        }
        return value == null || value.isBlank() ? fallback : value.strip().replaceAll("/+$", "");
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

    /** Runs redis-cli in the Redis container; the output has one value per line because there is no terminal. */
    static String redisCli(String... args) {
        List<String> command = new ArrayList<>(List.of("exec", "-T", "redis", "redis-cli"));
        command.addAll(List.of(args));
        return compose(command.toArray(String[]::new));
    }

    /** A setting in seconds from a service's application.yml (a bare number counts as seconds), so test bounds follow the real settings. */
    static double configSeconds(String module, String key) {
        Path file = REPO_ROOT.resolve(module).resolve("src/main/resources/application.yml");
        Pattern pattern = Pattern.compile("^\\s*" + Pattern.quote(key) + ":\\s*(\\d+)(ms|s)?\\s*$");
        try {
            for (String line : Files.readAllLines(file)) {
                Matcher matcher = pattern.matcher(line);
                if (matcher.matches()) {
                    double value = Double.parseDouble(matcher.group(1));
                    return "ms".equals(matcher.group(2)) ? value / 1000 : value;
                }
            }
        } catch (IOException e) {
            throw new AssertionError("Could not read " + file, e);
        }
        throw new AssertionError("No '" + key + "' in " + file);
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
