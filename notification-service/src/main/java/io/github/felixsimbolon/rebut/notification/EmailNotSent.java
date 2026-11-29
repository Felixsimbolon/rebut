package io.github.felixsimbolon.rebut.notification;

/**
 * The mail server refused or did not answer. The message never holds the full address, and there is no cause, because the
 * mail library quotes the address in its own messages and the retry logs would carry it.
 */
class EmailNotSent extends RuntimeException {

    EmailNotSent(String message) {
        super(message);
    }
}
