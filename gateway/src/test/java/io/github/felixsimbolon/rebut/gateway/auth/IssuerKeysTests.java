package io.github.felixsimbolon.rebut.gateway.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.sun.net.httpserver.HttpServer;
import io.github.felixsimbolon.rebut.gateway.GatewayProperties;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class IssuerKeysTests {

    private static final Duration NEVER = Duration.ofHours(1);

    private final AtomicInteger fetches = new AtomicInteger();
    private volatile String served;
    private HttpServer identity;

    @BeforeEach
    void start() throws IOException {
        identity = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        identity.createContext("/", exchange -> {
            fetches.incrementAndGet();
            byte[] body = served == null ? new byte[0] : served.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(served == null ? 500 : 200, body.length == 0 ? -1 : body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        identity.start();
    }

    @AfterEach
    void stop() {
        identity.stop(0);
    }

    @Test
    void manyTokensWithUnknownKeyIdsCauseOneFetchPerInterval() throws Exception {
        serve(key("known"));
        IssuerKeys keys = keys(NEVER, NEVER);

        assertThat(keys.find("known")).isNotNull();
        for (int i = 0; i < 20; i++) {
            assertThat(keys.find("made-up-" + i)).isNull();
        }

        assertThat(fetches).hasValue(1);
    }

    @Test
    void aKeyIdentityHasDroppedStopsBeingTrustedOnceTheCacheIsOld() throws Exception {
        serve(key("old"), key("new"));
        IssuerKeys keys = keys(Duration.ZERO, Duration.ZERO);
        assertThat(keys.find("old")).isNotNull();

        serve(key("new"));

        assertThat(keys.find("old")).isNull();
    }

    @Test
    void theFirstTokenOfAReplacementKeyDropsTheRevokedOne() throws Exception {
        serve(key("leaked"));
        IssuerKeys keys = keys(Duration.ZERO, NEVER);
        assertThat(keys.find("leaked")).isNotNull();

        serve(key("replacement"));

        assertThat(keys.find("replacement")).isNotNull();
        assertThat(keys.find("leaked")).isNull();
    }

    @Test
    void aReloadDropsARevokedKeyWithoutWaitingForTheIntervalOrTheAge() throws Exception {
        serve(key("leaked"));
        IssuerKeys keys = keys(NEVER, NEVER);
        assertThat(keys.find("leaked")).isNotNull();
        serve(key("replacement"));
        assertThat(keys.find("leaked")).isNotNull();

        assertThat(keys.reload()).containsExactly("replacement");

        assertThat(keys.find("leaked")).isNull();
    }

    @Test
    void aReloadWhileIdentityCannotBeAskedFailsAndKeepsTheKeys() throws Exception {
        serve(key("known"));
        IssuerKeys keys = keys(NEVER, NEVER);
        assertThat(keys.find("known")).isNotNull();

        served = null;

        assertThatThrownBy(keys::reload).isInstanceOf(IssuerKeys.Unavailable.class);
        assertThat(keys.find("known")).isNotNull();
    }

    @Test
    void cachedKeysSurviveAnIdentityOutage() throws Exception {
        serve(key("known"));
        IssuerKeys keys = keys(Duration.ZERO, Duration.ZERO);
        assertThat(keys.find("known")).isNotNull();

        served = null;

        assertThat(keys.find("known")).isNotNull();
        assertThatThrownBy(() -> keys.find("other")).isInstanceOf(IssuerKeys.Unavailable.class);
    }

    @Test
    void extraKeysAreReadFromPemAndJwksFilesAndNeverNeedIdentity(@TempDir Path directory) throws Exception {
        RSAKey inPem = key("unused");
        RSAKey inJwks = key("from-jwks");
        Path pem = Files.writeString(directory.resolve("extra.pem"), "-----BEGIN PUBLIC KEY-----\n"
                + Base64.getMimeEncoder().encodeToString(inPem.toRSAPublicKey().getEncoded())
                + "\n-----END PUBLIC KEY-----\n");
        Path jwks = Files.writeString(directory.resolve("extra.json"),
                new JWKSet(inJwks.toPublicJWK()).toString());

        IssuerKeys keys = keys(NEVER, NEVER, pem.toString(), "file:" + jwks);

        assertThat(keys.find(inPem.computeThumbprint().toString())).isEqualTo(inPem.toRSAPublicKey());
        assertThat(keys.find("from-jwks")).isEqualTo(inJwks.toRSAPublicKey());
        assertThat(fetches).hasValue(0);
    }

    @Test
    void aKeyFileThatCannotBeReadStopsTheStart() {
        assertThatThrownBy(() -> keys(NEVER, NEVER, "classpath:no-such-file.pem"))
                .isInstanceOf(IllegalStateException.class);
    }

    private IssuerKeys keys(Duration minRefetchInterval, Duration maxAge, String... extra) {
        String url = "http://127.0.0.1:" + identity.getAddress().getPort();
        AuthProperties properties = new AuthProperties("rebut-identity", "rebut-gateway", url + "/jwks",
                Duration.ZERO, minRefetchInterval, maxAge, Duration.ofSeconds(5), Arrays.asList(extra));
        return new IssuerKeys(properties, new GatewayProperties(url, url, url, List.of()));
    }

    private void serve(RSAKey... keys) {
        served = new JWKSet(Arrays.<com.nimbusds.jose.jwk.JWK>asList(keys)).toPublicJWKSet().toString();
    }

    private static RSAKey key(String id) throws JOSEException {
        return new RSAKeyGenerator(2048).keyID(id).generate();
    }
}
