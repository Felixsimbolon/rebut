package io.github.felixsimbolon.rebut.demo.buy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.felixsimbolon.rebut.demo.DemoProperties;
import io.github.felixsimbolon.rebut.demo.Upstream;
import io.github.felixsimbolon.rebut.demo.Upstream.Reply;
import io.github.felixsimbolon.rebut.demo.buy.BuyerProxy.Proxied;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class TicketProxyTests {

    private static final String GATEWAY = "http://gateway:8080";
    private static final Buyer BUYER = new Buyer("user-1", () -> "token-1");
    private static final Map<String, String> WHO = Map.of("Authorization", "Bearer token-1");
    private static final UUID TICKET = UUID.randomUUID();
    private static final UUID LISTING = UUID.randomUUID();
    private static final UUID RESALE = UUID.randomUUID();

    private final DemoProperties props = new DemoProperties(GATEWAY, null, null, null, Map.of(), null, null, null,
            Duration.ofMinutes(10), Duration.ofSeconds(15), Duration.ofMillis(500), Duration.ofSeconds(20),
            new DemoProperties.Limits(500, 1000, 20, 60, 100), new DemoProperties.Defaults(200, 60, 5, true, 20, 10), 4);
    private final Upstream http = mock(Upstream.class);
    private final TicketProxy proxy = new TicketProxy(props, http, JsonMapper.builder().build());

    @Test
    void aClaimGoesToOrderWithTheCodeTrimmedAndTheAccountsEmail() throws Exception {
        when(http.post(anyString(), anyString(), anyMap())).thenReturn(new Reply(200, "{}", null));

        proxy.claim(BUYER, "  ABCD-EFGH  ", "bo@example.com");

        verify(http).post(GATEWAY + "/tickets/claim", "{\"code\":\"ABCD-EFGH\",\"email\":\"bo@example.com\"}", WHO);
    }

    @Test
    void aListingNamesItsPriceAndAReservationItsKey() throws Exception {
        when(http.post(anyString(), anyString(), anyMap())).thenReturn(new Reply(201, "{}", null));

        proxy.list(BUYER, TICKET, 50000L, null);
        proxy.reserve(BUYER, LISTING, "click-1", null);

        verify(http).post(GATEWAY + "/tickets/" + TICKET + "/listing", "{\"price\":50000}", WHO);
        verify(http).post(GATEWAY + "/listings/" + LISTING + "/reserve", "{}",
                Map.of("Authorization", "Bearer token-1", "Idempotency-Key", "click-1"));
    }

    @Test
    void aTransferAndItsCancelHaveNoBody() throws Exception {
        when(http.post(anyString(), isNull(), anyMap())).thenReturn(new Reply(201, "{}", null));

        proxy.startTransfer(BUYER, TICKET);
        proxy.cancelTransfer(BUYER, TICKET);
        proxy.cancelListing(BUYER, TICKET);

        verify(http).post(GATEWAY + "/tickets/" + TICKET + "/transfer", null, WHO);
        verify(http).post(GATEWAY + "/tickets/" + TICKET + "/transfer/cancel", null, WHO);
        verify(http).post(GATEWAY + "/tickets/" + TICKET + "/listing/cancel", null, WHO);
    }

    @Test
    void payingSendsTheFakeBanksTokenForTheCardName() throws Exception {
        when(http.post(anyString(), anyString(), anyMap())).thenReturn(new Reply(202, "{}", null));

        proxy.pay(BUYER, RESALE, "no_reply");

        verify(http).post(GATEWAY + "/resales/" + RESALE + "/pay", "{\"paymentMethod\":\"tok_no_reply\"}", WHO);
    }

    @Test
    void aResaleCarriesThisDemosClock() throws Exception {
        when(http.get(anyString(), anyMap())).thenReturn(new Reply(200, "{\"status\":\"RESERVED\"}", null));

        Proxied seen = proxy.resale(BUYER, RESALE);

        assertThat(seen.body()).contains("\"status\":\"RESERVED\"").contains("\"serverTime\":");
    }

    @Test
    void whatCannotBeRightIsRefusedBeforeAnyCall() {
        assertThatThrownBy(() -> proxy.claim(BUYER, "  ", null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> proxy.claim(BUYER, "x".repeat(65), null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> proxy.list(BUYER, TICKET, 0L, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> proxy.list(BUYER, TICKET, null, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> proxy.reserve(BUYER, LISTING, " ", null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> proxy.pay(BUYER, RESALE, "gold")).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(http);
    }
}
