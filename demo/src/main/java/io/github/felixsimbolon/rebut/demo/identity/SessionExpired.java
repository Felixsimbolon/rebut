package io.github.felixsimbolon.rebut.demo.identity;

/** Identity no longer accepts the session's refresh token, so the person has to log in again. */
public class SessionExpired extends RuntimeException {

    public SessionExpired() {
        super("Log in to do this.");
    }
}
