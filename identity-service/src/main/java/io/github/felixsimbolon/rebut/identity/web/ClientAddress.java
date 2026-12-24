package io.github.felixsimbolon.rebut.identity.web;

import jakarta.servlet.http.HttpServletRequest;
import java.util.regex.Pattern;

/**
 * The person's address for the limiters. This service has no published port; its callers, the gateway and the demo,
 * send the address they saw in X-Client-Address. The gateway replaces whatever a client sent under that name.
 */
final class ClientAddress {

    static final String HEADER = "X-Client-Address";
    private static final Pattern ADDRESS = Pattern.compile("[0-9A-Fa-f:.%a-z]{2,64}");

    private ClientAddress() {
    }

    static String of(HttpServletRequest request) {
        String sent = request.getHeader(HEADER);
        return sent != null && ADDRESS.matcher(sent).matches() ? sent : request.getRemoteAddr();
    }
}
