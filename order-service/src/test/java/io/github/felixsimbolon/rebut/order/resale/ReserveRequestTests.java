package io.github.felixsimbolon.rebut.order.resale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import jakarta.validation.Validation;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.json.JsonMapper;

/** What POST /listings/{id}/reserve accepts as a request, without a database. */
class ReserveRequestTests {

    private static final UUID LISTING = UUID.randomUUID();

    /** What REST Assured and {@code curl -d ''} put on a POST that has nothing in it. */
    private static final String FORM = "application/x-www-form-urlencoded; charset=ISO-8859-1";

    private final Purchases purchases = mock(Purchases.class);
    private final MockMvcTester mvc = MockMvcTester.of(new ResaleController(purchases, JsonMapper.builder().build(),
            Validation.buildDefaultValidatorFactory().getValidator()));

    @Test
    void anEmptyRequestIsAcceptedWhateverContentTypeItNames() {
        reserves(null);

        for (String type : new String[] {null, FORM, MediaType.APPLICATION_JSON_VALUE, MediaType.TEXT_PLAIN_VALUE}) {
            var request = mvc.post().uri("/listings/" + LISTING + "/reserve")
                    .header("X-Buyer-Id", "bob").header("Idempotency-Key", "k1");
            if (type != null) {
                request.header("Content-Type", type);
            }
            assertThat(request.exchange()).as("Content-Type %s", type).hasStatus(HttpStatus.CREATED);
        }
    }

    @Test
    void anEmailInTheBodyIsPassedOn() {
        reserves("bob@example.com");

        assertThat(reserve("{\"email\":\"bob@example.com\"}")).hasStatus(HttpStatus.CREATED);

        verify(purchases).reserve(LISTING, "bob", "k1", "bob@example.com");
    }

    @Test
    void aBodyThatIsNotJsonOrHasABadEmailIsRefused() {
        assertThat(reserve("email=bob%40example.com")).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(reserve("{\"email\":\"not an address\"}")).hasStatus(HttpStatus.BAD_REQUEST);

        verifyNoInteractions(purchases);
    }

    private MvcTestResult reserve(String body) {
        return mvc.post().uri("/listings/" + LISTING + "/reserve").header("X-Buyer-Id", "bob")
                .header("Idempotency-Key", "k1").contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }

    private void reserves(String email) {
        var purchase = new Purchases.Purchase(UUID.randomUUID(), LISTING, "bob", ResaleStatus.RESERVED, 100_000,
                Instant.now(), null, email, UUID.randomUUID(), "alice", null, UUID.randomUUID(), UUID.randomUUID(), null);
        when(purchases.reserve(any(), any(), any(), any())).thenReturn(new Purchases.Reserved(purchase, true));
    }
}
