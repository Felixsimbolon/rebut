package io.github.felixsimbolon.rebut.identity;

import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jwt.SignedJWT;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Needs Docker: the whole service on a real Postgres, so the wiring of Flyway, the seeded admin, the keys and rotation is checked. */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT,
        properties = {"identity.admin.username=admin", "identity.admin.password=test-admin-pw"})
class IdentityContextTests {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18.7");

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final HttpClient http = HttpClient.newHttpClient();

    @Value("${local.server.port}")
    int port;

    @Value("${local.management.port}")
    int managementPort;

    private HttpResponse<String> send(String url, String body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url));
        if (body != null) {
            request.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body));
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode adminLogIn() throws Exception {
        HttpResponse<String> response = send("http://localhost:" + port + "/auth/login",
                "{\"username\":\"admin\",\"password\":\"test-admin-pw\"}");
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return JSON.readTree(response.body());
    }

    @Test
    void theSeededAdminLogsInAndARotationThroughTheManagementPortKeepsTheOldKeyPublished() throws Exception {
        JsonNode before = adminLogIn();
        assertThat(before.path("account").path("role").asString()).isEqualTo("ADMIN");
        String oldKid = SignedJWT.parse(before.path("accessToken").asString()).getHeader().getKeyID();

        HttpRequest rotate = HttpRequest.newBuilder(URI.create("http://localhost:" + managementPort + "/actuator/signingkeys"))
                .POST(HttpRequest.BodyPublishers.noBody()).build();
        assertThat(http.send(rotate, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(200);

        String newKid = SignedJWT.parse(adminLogIn().path("accessToken").asString()).getHeader().getKeyID();
        assertThat(newKid).isNotEqualTo(oldKid);
        JsonNode jwks = JSON.readTree(send("http://localhost:" + port + "/.well-known/jwks.json", null).body());
        assertThat(jwks.path("keys")).extracting(k -> k.path("kid").asString()).contains(oldKid, newKid);
        HttpRequest me = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/auth/me"))
                .header("Authorization", "Bearer " + before.path("accessToken").asString()).build();
        assertThat(http.send(me, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(200);
    }

    @Test
    void theRotationEndpointIsNotOnTheMainPort() throws Exception {
        assertThat(send("http://localhost:" + port + "/actuator/signingkeys", null).statusCode()).isEqualTo(404);
    }
}
