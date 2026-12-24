package io.github.felixsimbolon.rebut.demo.buy;

import io.github.felixsimbolon.rebut.demo.identity.AccessToken;

/** Whom a call to a buyer route is made for. The gateway takes the id from the token, the demo keeps it for itself. */
public record Buyer(String id, AccessToken token) {
}
