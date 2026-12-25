package io.github.felixsimbolon.rebut.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.AbstractConstruct;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.Tag;

/**
 * Reads the compose files and the load balancer's configuration without Docker: every second instance is the first one
 * apart from its names, nothing calls lb on a port it does not listen on, and no host port is published twice. Compose
 * itself is not run, so this merges the files by the rules they rely on and does not prove that compose reads them.
 */
class ScaleComposeTests {

    private static final Path ROOT = Path.of("..");
    private static final List<String> SCALED =
            List.of("gateway", "order-service", "inventory-service", "payment-service", "notification-service",
                    "identity-service");
    private static final Set<String> NAMES_OF_ITS_OWN =
            Set.of("SPRING_KAFKA_CLIENTID", "MANAGEMENT_METRICS_TAGS_REPLICA", "OTEL_RESOURCE_ATTRIBUTES");

    /** What {@code !reset} leaves: the merge removes the key. */
    private static final Object RESET = new Object();

    @ParameterizedTest
    @ValueSource(strings = {"", "scale.limits", "e2e", "load", "public", "stock-gate", "tracing"})
    void eachSecondInstanceIsTheFirstApartFromItsNames(String override) throws IOException {
        Map<String, Object> services = scale(override);

        for (String name : SCALED) {
            Map<String, Object> first = map(services.get(name));
            Map<String, Object> second = map(services.get(name + "-2"));
            Map<String, Object> firstEnv = new LinkedHashMap<>(map(first.get("environment")));
            Map<String, Object> secondEnv = new LinkedHashMap<>(map(second.get("environment")));
            for (String own : NAMES_OF_ITS_OWN) {
                if (firstEnv.containsKey(own)) {
                    assertThat(secondEnv.get(own)).as("%s of %s-2", own, name).isNotNull().isNotEqualTo(firstEnv.get(own));
                }
                firstEnv.remove(own);
                secondEnv.remove(own);
            }
            assertThat(secondEnv).as("environment of %s-2", name).isEqualTo(firstEnv);
            for (String key : List.of("build", "image", "mem_limit", "healthcheck", "depends_on", "volumes", "restart")) {
                assertThat(second.get(key)).as("%s of %s-2", key, name).isEqualTo(first.get(key));
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "scale.limits", "e2e", "load", "public", "stock-gate", "tracing"})
    void everyServiceIsDefinedAndNoHostPortIsPublishedTwice(String override) throws IOException {
        Map<String, Object> services = scale(override);
        Map<String, String> published = new HashMap<>();

        services.forEach((name, value) -> {
            Map<String, Object> service = map(value);
            assertThat(service.containsKey("image") || service.containsKey("build")).as("%s has an image", name).isTrue();
            Set<String> active = Set.of("demo", "observability");
            assertThat(list(service.get("profiles"))).as("profiles of %s", name).allMatch(active::contains);
            assertThat(services.keySet()).as("dependencies of %s", name).containsAll(map(service.get("depends_on")).keySet());
            for (Object port : list(service.get("ports"))) {
                String[] parts = port.toString().split(":");
                String host = parts[parts.length - 2];
                assertThat(published.put(host, name)).as("host port %s, published by %s", host, name).isNull();
            }
        });
    }

    @Test
    void lbListensWherePeopleCallItAndNamesOnlyRealServices() throws IOException {
        Map<String, Object> services = scale("");
        String nginx = Files.readString(ROOT.resolve("docker/nginx/nginx.conf")).replace("\r", "");
        List<String> listening = all(nginx, "(?m)^\\s*listen\\s+(?:[0-9.]+:)?(\\d+)");

        Set<String> called = new java.util.HashSet<>();
        services.values().forEach(service -> map(map(service).get("environment")).values()
                .forEach(value -> called.addAll(all(String.valueOf(value), "//lb:(\\d+)"))));
        assertThat(called).isNotEmpty();
        assertThat(listening).containsAll(called);

        List<String> behind = all(nginx, "(?m)^\\s*server\\s+([a-z0-9-]+):\\d+\\s+resolve");
        assertThat(behind).isNotEmpty();
        assertThat(services.keySet()).containsAll(behind);
        for (String name : SCALED) {
            assertThat(behind).contains(name, name + "-2");
        }
        // A POST that may have reached an instance must not be sent to the other one.
        assertThat(nginx.replaceAll("#.*", "")).doesNotContain("non_idempotent");
    }

    @Test
    void theLimitsFileGivesBackTheBaseFilesMemoryLimits() throws IOException {
        Map<String, Object> base = map(load("docker-compose.yml").get("services"));
        Map<String, Object> services = scale("scale.limits");

        for (String name : SCALED) {
            Object limit = map(base.get(name)).get("mem_limit");
            assertThat(map(services.get(name)).get("mem_limit")).as("mem_limit of %s", name).isEqualTo(limit);
            assertThat(map(services.get(name + "-2")).get("mem_limit")).as("mem_limit of %s-2", name).isEqualTo(limit);
        }
    }

    @Test
    void withoutTheScaleFileThereAreNoSecondInstances() throws IOException {
        Map<String, Object> services = map(load("docker-compose.yml").get("services"));

        for (String name : SCALED) {
            assertThat(list(map(services.get(name + "-2")).get("profiles"))).isEqualTo(List.of("scale"));
        }
        assertThat(list(map(services.get("lb")).get("profiles"))).isEqualTo(List.of("scale"));
    }

    /** The services of the base file, the scale file and one other override, in the order the scale file asks for. */
    private static Map<String, Object> scale(String override) throws IOException {
        List<String> files = new ArrayList<>(List.of("docker-compose.yml", "docker-compose.scale.yml"));
        if (!override.isEmpty()) {
            files.add("docker-compose." + override + ".yml");
        }
        Map<String, Object> model = new LinkedHashMap<>();
        for (String file : files) {
            model = merge(model, load(file));
        }
        return map(model.get("services"));
    }

    private static Map<String, Object> merge(Map<String, Object> under, Map<String, Object> over) {
        Map<String, Object> result = new LinkedHashMap<>(under);
        over.forEach((key, value) -> {
            Object before = result.get(key);
            if (value == RESET) {
                result.remove(key);
            } else if (before instanceof Map<?, ?> && value instanceof Map<?, ?>) {
                result.put(key, merge(map(before), map(value)));
            } else if (value instanceof Map<?, ?>) {
                result.put(key, merge(new LinkedHashMap<>(), map(value)));
            } else if (before instanceof List<?> && (key.equals("ports") || key.equals("volumes"))) {
                List<Object> joined = new ArrayList<>(list(before));
                for (Object item : list(value)) {
                    // A volume on the same path in the container replaces the one under it.
                    if (key.equals("volumes")) {
                        joined.removeIf(other -> target(other).equals(target(item)));
                    }
                    joined.add(item);
                }
                result.put(key, joined);
            } else {
                result.put(key, value);
            }
        });
        return result;
    }

    private static String target(Object volume) {
        String[] parts = volume.toString().split(":");
        return parts.length > 1 ? parts[1] : parts[0];
    }

    private static Map<String, Object> load(String file) throws IOException {
        class Tags extends SafeConstructor {
            Tags() {
                super(new LoaderOptions());
                yamlConstructors.put(new Tag("!reset"), new AbstractConstruct() {
                    @Override
                    public Object construct(Node node) {
                        return RESET;
                    }
                });
            }
        }
        return new Yaml(new Tags()).load(Files.readString(ROOT.resolve(file)));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return value == null ? Map.of() : (Map<String, Object>) value;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> list(Object value) {
        return value == null || value == RESET ? List.of() : (List<Object>) value;
    }

    private static List<String> all(String text, String pattern) {
        List<String> found = new ArrayList<>();
        Matcher matcher = Pattern.compile(pattern).matcher(text);
        while (matcher.find()) {
            found.add(matcher.group(1));
        }
        return found;
    }
}
