package io.github.felixsimbolon.rebut.order.tickets;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** A ticket or resale request that cannot be done, with the status and the sentence the buyer gets. */
public class Refusal extends ResponseStatusException {

    private Refusal(HttpStatus status, String reason) {
        super(status, reason);
    }

    public static Refusal badRequest(String reason) {
        return new Refusal(HttpStatus.BAD_REQUEST, reason);
    }

    /** Also the answer for another buyer's ticket, so ids cannot be probed. */
    public static Refusal notFound(String reason) {
        return new Refusal(HttpStatus.NOT_FOUND, reason);
    }

    public static Refusal conflict(String reason) {
        return new Refusal(HttpStatus.CONFLICT, reason);
    }

    public static Refusal unprocessable(String reason) {
        return new Refusal(HttpStatus.UNPROCESSABLE_CONTENT, reason);
    }
}
