package io.github.felixsimbolon.rebut.demo.web;

import io.github.felixsimbolon.rebut.demo.buy.BuyerProxy.Proxied;
import java.io.IOException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;

/** Turns what a proxy got from another service into the demo's own answer. */
final class Forwarded {

    interface Call {

        Proxied run() throws IOException, InterruptedException;
    }

    private Forwarded() {
    }

    /** The other service's own answer goes through unchanged, so the page can show a 429 with its Retry-After or a 409 with its message. */
    static ResponseEntity<String> call(Call call) {
        try {
            Proxied reply = call.run();
            ResponseEntity.BodyBuilder response = ResponseEntity.status(reply.status()).contentType(MediaType.APPLICATION_JSON);
            if (reply.retryAfter() != null) {
                response.header(HttpHeaders.RETRY_AFTER, Long.toString(reply.retryAfter()));
            }
            return response.body(reply.body());
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        } catch (IllegalStateException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, e.getMessage());
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "The service did not answer: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Interrupted");
        }
    }
}
