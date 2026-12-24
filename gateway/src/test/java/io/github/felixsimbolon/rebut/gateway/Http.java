package io.github.felixsimbolon.rebut.gateway;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Plain JDK client so the tests see exactly what a buyer's client would see, redirects included. A test names the
 * buyer with an X-Buyer-Id pair; unless the client is verbatim, that is sent as a signed token for the buyer.
 */
final class Http {

    private static final HttpClient CLIENT = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    private final String baseUrl;
    private final boolean verbatim;

    Http(int port) {
        this(port, false);
    }

    private Http(int port, boolean verbatim) {
        this.baseUrl = "http://localhost:" + port;
        this.verbatim = verbatim;
    }

    /** Sends the headers exactly as given. */
    static Http verbatim(int port) {
        return new Http(port, true);
    }

    HttpResponse<String> get(String path, String... headers) {
        return send(HttpRequest.newBuilder(URI.create(baseUrl + path)).GET(), headers);
    }

    HttpResponse<String> post(String path, String body, String... headers) {
        return send(HttpRequest.newBuilder(URI.create(baseUrl + path)).POST(BodyPublishers.ofString(body)), headers);
    }

    HttpResponse<String> delete(String path, String... headers) {
        return send(HttpRequest.newBuilder(URI.create(baseUrl + path)).DELETE(), headers);
    }

    private HttpResponse<String> send(HttpRequest.Builder builder, String... headers) {
        builder.timeout(Duration.ofSeconds(30));
        if (headers.length > 0) {
            builder.headers(verbatim ? headers : asBuyer(headers));
        }
        try {
            return CLIENT.send(builder.build(), BodyHandlers.ofString());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static String[] asBuyer(String[] headers) {
        List<String> sent = new ArrayList<>();
        for (int i = 0; i < headers.length; i += 2) {
            if (headers[i].equals("X-Buyer-Id") && !headers[i + 1].isBlank()) {
                sent.addAll(List.of("Authorization", "Bearer " + TestTokens.forBuyer(headers[i + 1]),
                        "X-Forwarded-For", TestTokens.address(headers[i + 1])));
            } else {
                sent.addAll(List.of(headers[i], headers[i + 1]));
            }
        }
        return sent.toArray(String[]::new);
    }
}
