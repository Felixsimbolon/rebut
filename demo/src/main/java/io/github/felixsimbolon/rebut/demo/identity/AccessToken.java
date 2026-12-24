package io.github.felixsimbolon.rebut.demo.identity;

import java.io.IOException;

/** Where a call to the gateway gets its bearer token from, at the moment it is sent. */
@FunctionalInterface
public interface AccessToken {

    String value() throws IOException, InterruptedException;
}
