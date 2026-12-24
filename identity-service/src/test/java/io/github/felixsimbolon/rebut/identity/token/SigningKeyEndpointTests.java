package io.github.felixsimbolon.rebut.identity.token;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.felixsimbolon.rebut.identity.IdentityProperties;
import io.github.felixsimbolon.rebut.identity.TestSettings;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.time.Clock;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.json.JsonMapper;

/** The management endpoint over real HTTP, with the keys in a list: the calls the README and the tests make. */
@SpringBootTest(classes = SigningKeyEndpointTests.OnlyTheEndpoint.class, webEnvironment = WebEnvironment.RANDOM_PORT,
        properties = "management.endpoints.web.exposure.include=signingkeys")
class SigningKeyEndpointTests {

    /** No component scan and no data source, so nothing needs a database, the rotation's transaction included. */
    @SpringBootConfiguration
    @EnableAutoConfiguration(excludeName = "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration")
    @Import({SigningKeyEndpoint.class, KeyRing.class, KeyCipher.class})
    static class OnlyTheEndpoint {

        @Bean
        SigningKeyStore store() {
            return new TestSigningKeys();
        }

        @Bean
        IdentityProperties identityProperties() {
            return TestSettings.defaults();
        }

        @Bean
        Clock clock() {
            return Clock.systemUTC();
        }
    }

    private final HttpClient http = HttpClient.newHttpClient();
    private final JsonMapper json = JsonMapper.builder().build();

    @Value("${local.management.port}")
    int port;

    private HttpResponse<String> send(String method, String path, String... headers) throws Exception {
        HttpRequest.Builder request = HttpRequest
                .newBuilder(URI.create("http://localhost:" + port + "/actuator/signingkeys" + path))
                .method(method, BodyPublishers.noBody());
        for (int i = 0; i + 1 < headers.length; i += 2) {
            request.header(headers[i], headers[i + 1]);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private String active() throws Exception {
        return json.readTree(send("GET", "").body()).path("active").asString();
    }

    @Test
    void aDeleteRevokesThatKeyAndAnUnknownIdIsNotFound() throws Exception {
        String leaked = active();

        HttpResponse<String> revoked = send("DELETE", "/" + leaked);

        assertThat(revoked.statusCode()).as(revoked.body()).isEqualTo(200);
        assertThat(json.readTree(revoked.body()).path("active").asString()).isNotEqualTo(leaked);
        assertThat(json.readTree(revoked.body()).path("published")).extracting(kid -> kid.asString())
                .doesNotContain(leaked);
        assertThat(send("DELETE", "/" + leaked).statusCode()).isEqualTo(404);
    }

    @Test
    void aPlainPostAndAJsonPostWithoutABodyBothRotate() throws Exception {
        String first = active();

        HttpResponse<String> plain = send("POST", "");
        assertThat(plain.statusCode()).as(plain.body()).isEqualTo(200);
        String second = active();
        HttpResponse<String> declared = send("POST", "", "Content-Type", "application/json");
        assertThat(declared.statusCode()).as(declared.body()).isEqualTo(200);

        assertThat(second).isNotEqualTo(first);
        assertThat(active()).isNotEqualTo(second);
    }
}
