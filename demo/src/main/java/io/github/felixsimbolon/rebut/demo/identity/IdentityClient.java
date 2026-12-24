package io.github.felixsimbolon.rebut.demo.identity;

import io.github.felixsimbolon.rebut.demo.Upstream;
import io.github.felixsimbolon.rebut.demo.Upstream.Reply;
import java.io.IOException;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** The demo's calls to the identity service, directly on the compose network and not through the gateway. */
@Component
public class IdentityClient {

    public record Account(UUID id, String username, String email, String role) {
    }

    public record Grant(String accessToken, long expiresIn, String refreshToken, Account account) {
    }

    /** {@code grant} is null unless identity handed out tokens, and {@code message} is then its reason. */
    public record Answer(int status, Grant grant, String message, Long retryAfter) {
    }

    /** Tokens by subject, all expiring at the same moment. */
    public record Minted(Map<String, String> tokens, Instant expiresAt) {
    }

    private final Upstream http;
    private final JsonMapper json;
    private final String url;

    public IdentityClient(Upstream http, JsonMapper json, IdentityProperties properties) {
        this.http = http;
        this.json = json;
        this.url = properties.url();
    }

    /** The browser's address goes along, because identity limits sign ups and wrong passwords by it. */
    public Answer signUp(String username, String password, String email, String address)
            throws IOException, InterruptedException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("username", username);
        body.put("password", password);
        body.put("email", email);
        return tokens("/auth/signup", body, Map.of("X-Client-Address", address));
    }

    public Answer logIn(String username, String password, String address) throws IOException, InterruptedException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("username", username);
        body.put("password", password);
        return tokens("/auth/login", body, Map.of("X-Client-Address", address));
    }

    public Answer refresh(String refreshToken) throws IOException, InterruptedException {
        return tokens("/auth/refresh", Map.of("refreshToken", refreshToken), Map.of());
    }

    public void logOut(String refreshToken) throws IOException, InterruptedException {
        Reply reply = http.post(url + "/auth/logout",
                json.writeValueAsString(Map.of("refreshToken", refreshToken)), Map.of());
        if (!reply.is2xx()) {
            throw new IOException("Log out answered " + reply.status());
        }
    }

    /** Empty when identity does not accept the token. */
    public Optional<Account> me(String accessToken) throws IOException, InterruptedException {
        Reply reply = http.get(url + "/auth/me", Map.of("Authorization", "Bearer " + accessToken));
        if (reply.status() == 401) {
            return Optional.empty();
        }
        if (reply.status() != 200) {
            throw new IOException("Identity answered " + reply.status());
        }
        return Optional.of(read(reply.body(), Account.class));
    }

    /** Tokens for simulated buyers; identity only mints subjects starting with rush- or you-. */
    public Minted mint(Collection<String> subjects) throws IOException, InterruptedException {
        Reply reply = http.post(url + "/internal/tokens",
                json.writeValueAsString(Map.of("subjects", List.copyOf(subjects))), Map.of());
        if (reply.status() != 200) {
            throw new IOException("Minting tokens answered " + reply.status() + " " + reply.body());
        }
        return read(reply.body(), Minted.class);
    }

    private Answer tokens(String path, Object body, Map<String, String> headers)
            throws IOException, InterruptedException {
        Reply reply = http.post(url + path, json.writeValueAsString(body), headers);
        if (reply.is2xx()) {
            return new Answer(reply.status(), read(reply.body(), Grant.class), null, null);
        }
        return new Answer(reply.status(), null, detail(reply.body()), reply.retryAfter());
    }

    private <T> T read(String body, Class<T> type) throws IOException {
        try {
            return json.readValue(body, type);
        } catch (JacksonException e) {
            throw new IOException("Identity's answer could not be read", e);
        }
    }

    private String detail(String body) {
        try {
            return json.readTree(body).path("detail").asString("");
        } catch (JacksonException e) {
            return "";
        }
    }
}
