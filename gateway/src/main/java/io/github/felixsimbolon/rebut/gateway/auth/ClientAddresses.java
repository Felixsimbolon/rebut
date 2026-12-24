package io.github.felixsimbolon.rebut.gateway.auth;

import io.github.felixsimbolon.rebut.gateway.GatewayProperties;
import jakarta.servlet.http.HttpServletRequest;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * The address a request is counted against. X-Forwarded-For is believed only as far as trusted proxies vouch for
 * it, otherwise anyone could pick a new address for every request.
 */
@Component
class ClientAddresses {

    private static final Logger log = LoggerFactory.getLogger(ClientAddresses.class);
    // A proxy named by host, such as a compose service, can change its address when it is recreated.
    private static final Duration NAME_CACHE = Duration.ofSeconds(30);

    private final List<Range> ranges = new ArrayList<>();
    private final List<String> names = new ArrayList<>();
    private Set<InetAddress> named = Set.of();
    private long resolvedAt;
    private boolean resolved;

    private record Range(byte[] network, int bits) {

        boolean contains(InetAddress address) {
            byte[] other = address.getAddress();
            if (other.length != network.length) {
                return false;
            }
            for (int bit = 0; bit < bits; bit++) {
                int mask = 0x80 >>> (bit % 8);
                if ((other[bit / 8] & mask) != (network[bit / 8] & mask)) {
                    return false;
                }
            }
            return true;
        }
    }

    ClientAddresses(GatewayProperties properties) {
        for (String entry : properties.trustedProxies()) {
            int slash = entry.indexOf('/');
            InetAddress literal = literal(slash < 0 ? entry : entry.substring(0, slash));
            if (literal != null) {
                byte[] network = literal.getAddress();
                ranges.add(new Range(network,
                        slash < 0 ? network.length * 8 : Integer.parseInt(entry.substring(slash + 1))));
            } else if (slash < 0) {
                names.add(entry);
            } else {
                throw new IllegalStateException("Not an address range: " + entry);
            }
        }
    }

    String of(HttpServletRequest request) {
        String remote = request.getRemoteAddr();
        List<String> forwarded = new ArrayList<>();
        for (String header : Collections.list(request.getHeaders("X-Forwarded-For"))) {
            Collections.addAll(forwarded, header.split(","));
        }
        String client = remote;
        InetAddress hop = literal(remote);
        // Right to left: each entry was written by the hop after it, so it counts only while that hop is trusted.
        for (int i = forwarded.size() - 1; i >= 0 && hop != null && isTrusted(hop); i--) {
            String entry = forwarded.get(i).trim();
            hop = literal(entry);
            if (hop != null) {
                client = hop.getHostAddress();
            }
        }
        return client;
    }

    private boolean isTrusted(InetAddress address) {
        return ranges.stream().anyMatch(range -> range.contains(address))
                || !names.isEmpty() && resolvedNames().contains(address);
    }

    /** Only literal addresses are parsed, so nothing a client sends can cause a DNS lookup. */
    private static InetAddress literal(String text) {
        try {
            return InetAddress.ofLiteral(text);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private synchronized Set<InetAddress> resolvedNames() {
        if (!resolved || System.nanoTime() - resolvedAt >= NAME_CACHE.toNanos()) {
            Set<InetAddress> addresses = new HashSet<>();
            for (String name : names) {
                try {
                    Collections.addAll(addresses, InetAddress.getAllByName(name));
                } catch (UnknownHostException e) {
                    log.debug("Trusted proxy {} does not resolve", name);
                }
            }
            named = addresses;
            resolvedAt = System.nanoTime();
            resolved = true;
        }
        return named;
    }
}
