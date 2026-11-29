package io.github.felixsimbolon.rebut.demo;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import org.springframework.stereotype.Component;

/** One shared HTTP client for every call to another service. */
@Component
public class Upstream {

    /** {@code retryAfter} is the Retry-After header in seconds, null when absent. */
    public record Reply(int status, String body, Long retryAfter) {

        public boolean is2xx() {
            return status >= 200 && status < 300;
        }
    }

    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(20);

    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(3))
            .build();

    public Reply get(String url, Map<String, String> headers) throws IOException, InterruptedException {
        return send("GET", url, null, headers, DEFAULT_TIMEOUT);
    }

    public Reply get(String url, Map<String, String> headers, Duration timeout) throws IOException, InterruptedException {
        return send("GET", url, null, headers, timeout);
    }

    public Reply post(String url, String json, Map<String, String> headers) throws IOException, InterruptedException {
        return send("POST", url, json, headers, DEFAULT_TIMEOUT);
    }

    public Reply patch(String url, String json, Map<String, String> headers) throws IOException, InterruptedException {
        return send("PATCH", url, json, headers, DEFAULT_TIMEOUT);
    }

    public Reply delete(String url) throws IOException, InterruptedException {
        return send("DELETE", url, null, Map.of(), DEFAULT_TIMEOUT);
    }

    private Reply send(String method, String url, String json, Map<String, String> headers, Duration timeout)
            throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url)).timeout(timeout);
        headers.forEach(request::header);
        if (json != null) {
            request.header("Content-Type", "application/json").method(method, HttpRequest.BodyPublishers.ofString(json));
        } else {
            request.method(method, HttpRequest.BodyPublishers.noBody());
        }
        HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        Long retryAfter = response.headers().firstValue("Retry-After").map(Upstream::seconds).orElse(null);
        return new Reply(response.statusCode(), response.body(), retryAfter);
    }

    private static Long seconds(String header) {
        try {
            return Long.parseLong(header.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
