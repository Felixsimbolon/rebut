package io.github.felixsimbolon.rebut.gateway.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.felixsimbolon.rebut.gateway.GatewayProperties;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class ClientAddressesTests {

    @Test
    void forwardedForFromAnUntrustedPeerIsIgnored() {
        assertThat(addresses().of(request("198.51.100.1", "203.0.113.5"))).isEqualTo("198.51.100.1");
        assertThat(addresses("10.0.0.0/8").of(request("198.51.100.1", "203.0.113.5"))).isEqualTo("198.51.100.1");
    }

    @Test
    void aTrustedProxyIsBelievedForTheLastHopOnly() {
        // The first entry is whatever the client claimed; the proxy appended the second.
        assertThat(addresses("10.0.0.0/8").of(request("10.1.2.3", "192.0.2.66, 203.0.113.5")))
                .isEqualTo("203.0.113.5");
    }

    @Test
    void aChainOfTrustedProxiesIsFollowedToTheFirstStranger() {
        ClientAddresses addresses = addresses("10.0.0.0/8", "172.16.0.9");

        assertThat(addresses.of(request("10.1.2.3", "203.0.113.5", "172.16.0.9"))).isEqualTo("203.0.113.5");
    }

    @Test
    void anEntryThatIsNotAnAddressEndsTheChain() {
        assertThat(addresses("10.0.0.0/8").of(request("10.1.2.3", "203.0.113.5, unknown"))).isEqualTo("10.1.2.3");
    }

    @Test
    void aProxyCanBeNamedByHost() {
        assertThat(addresses("localhost").of(request("127.0.0.1", "203.0.113.5"))).isEqualTo("203.0.113.5");
    }

    @Test
    void ipv6RangesWorkAndDoNotMatchIpv4() {
        assertThat(addresses("fd00::/8").of(request("fd00::2", "2001:db8::7"))).isEqualTo("2001:db8:0:0:0:0:0:7");
        assertThat(addresses("fd00::/8").of(request("10.1.2.3", "203.0.113.5"))).isEqualTo("10.1.2.3");
    }

    @Test
    void aRangeThatCannotBeParsedStopsTheStart() {
        assertThatThrownBy(() -> addresses("proxy/8")).isInstanceOf(IllegalStateException.class);
    }

    private static ClientAddresses addresses(String... trusted) {
        return new ClientAddresses(new GatewayProperties("", "", "", List.of(trusted)));
    }

    private static MockHttpServletRequest request(String remote, String... forwardedFor) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/events");
        request.setRemoteAddr(remote);
        for (String header : forwardedFor) {
            request.addHeader("X-Forwarded-For", header);
        }
        return request;
    }
}
