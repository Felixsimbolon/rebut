package io.github.felixsimbolon.rebut.gateway.waitingroom;

/** Redis did not answer, so the room cannot say who may order. Callers answer 503 and never guess. */
final class RoomUnavailable extends RuntimeException {

    RoomUnavailable(Throwable cause) {
        super("Waiting room store is not available", cause);
    }
}
