package io.github.felixsimbolon.rebut.notification;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** What a log line may say about an address: its first character and its domain. */
final class Mask {

    private Mask() {
    }

    static String email(String address) {
        int at = address == null ? -1 : address.lastIndexOf('@');
        if (at < 1) {
            return "***";
        }
        return address.charAt(0) + "***" + address.substring(at);
    }

    /** Replaces every copy of the address in a text, for messages from the mail library that quote it. */
    static String hideIn(String text, String address) {
        if (text == null || address == null || address.isEmpty()) {
            return text;
        }
        return Pattern.compile(Pattern.quote(address), Pattern.CASE_INSENSITIVE).matcher(text)
                .replaceAll(Matcher.quoteReplacement(email(address)));
    }
}
