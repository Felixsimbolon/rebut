import static java.nio.charset.StandardCharsets.UTF_8;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/**
 * Sends n requests at the same moment, each with its own buyer id, and prints how many got each status or timed out.
 * Mode "403" posts /orders without an admission token; "mixed" sends every second request to
 * POST /events/{event}/queue instead. Buyers are signed for with the test-only key, mounted at /key by run.sh.
 * Args: baseUrl categoryId eventId n mode timeoutSeconds
 */
public class Burst {
    public static void main(String[] args) throws Exception {
        String base = args[0];
        String category = args[1];
        String event = args[2];
        int n = Integer.parseInt(args[3]);
        String mode = args[4];
        int timeout = Integer.parseInt(args[5]);
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(timeout)).build();
        PrivateKey signing = testKey();
        Map<String, AtomicInteger> counts = new ConcurrentHashMap<>();
        CountDownLatch start = new CountDownLatch(1);
        long begin = System.nanoTime();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < n; i++) {
                int k = i;
                // Signed before the start signal, so signing does not spread the burst out.
                String authorization = bearer(signing, "burst-" + System.nanoTime() + "-" + k);
                pool.submit(() -> {
                    String key;
                    try {
                        start.await();
                        boolean queue = mode.equals("mixed") && k % 2 == 1;
                        HttpRequest.Builder request = HttpRequest.newBuilder()
                                .timeout(Duration.ofSeconds(timeout))
                                .header("Authorization", authorization);
                        if (queue) {
                            request.uri(URI.create(base + "/events/" + event + "/queue"))
                                    .POST(HttpRequest.BodyPublishers.noBody());
                        } else {
                            request.uri(URI.create(base + "/orders")).header("Content-Type", "application/json")
                                    .POST(HttpRequest.BodyPublishers.ofString(
                                            "{\"categoryId\":\"" + category + "\",\"quantity\":1}"));
                        }
                        HttpResponse<String> response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
                        key = (queue ? "queue " : "order ") + response.statusCode();
                    } catch (java.net.http.HttpTimeoutException e) {
                        key = "TIMEOUT";
                    } catch (Exception e) {
                        key = "ERR " + e.getClass().getSimpleName();
                    }
                    counts.computeIfAbsent(key, x -> new AtomicInteger()).incrementAndGet();
                });
            }
            start.countDown();
        }
        System.out.println("elapsed_ms=" + (System.nanoTime() - begin) / 1_000_000 + " " + new TreeMap<>(counts));
    }

    private static PrivateKey testKey() throws Exception {
        String base64 = Files.readAllLines(Path.of("/key/test-only-jwt-private-key.txt")).stream()
                .filter(line -> !line.startsWith("#"))
                .collect(Collectors.joining());
        return KeyFactory.getInstance("RSA")
                .generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(base64)));
    }

    private static String bearer(PrivateKey signing, String buyer) throws Exception {
        long now = System.currentTimeMillis() / 1000;
        Base64.Encoder base64 = Base64.getUrlEncoder().withoutPadding();
        String signed = base64.encodeToString("{\"alg\":\"RS256\",\"kid\":\"rebut-test-only\"}".getBytes(UTF_8)) + "."
                + base64.encodeToString(("{\"sub\":\"" + buyer + "\",\"iss\":\"rebut-identity\",\"aud\":\"rebut-gateway\","
                        + "\"iat\":" + now + ",\"exp\":" + (now + 3600) + "}").getBytes(UTF_8));
        Signature signature = Signature.getInstance("SHA256withRSA");
        signature.initSign(signing);
        signature.update(signed.getBytes(UTF_8));
        return "Bearer " + signed + "." + base64.encodeToString(signature.sign());
    }
}
