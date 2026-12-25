package io.github.felixsimbolon.rebut.order;

/** Only a loose shape check on optional email fields: the mail server is the judge of whether an address exists. */
public final class EmailShape {

    public static final String REGEX = "[^@\\s]+@[^@\\s]+\\.[^@\\s]+";

    private EmailShape() {
    }
}
