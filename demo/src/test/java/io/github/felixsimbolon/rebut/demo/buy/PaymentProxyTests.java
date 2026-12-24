package io.github.felixsimbolon.rebut.demo.buy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.felixsimbolon.rebut.demo.DemoProperties;
import io.github.felixsimbolon.rebut.demo.Upstream;
import io.github.felixsimbolon.rebut.demo.Upstream.Reply;
import io.github.felixsimbolon.rebut.demo.buy.BuyerProxy.Proxied;
import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class PaymentProxyTests {

    private static final String GATEWAY = "http://gateway:8080";
    private static final String CODE = "1234567890123456";
    private static final String PAYER = "203.0.113.5";
    private static final UUID EVENT = UUID.randomUUID();
    private static final UUID CATEGORY = UUID.randomUUID();

    private final DemoProperties props = new DemoProperties(GATEWAY, null, null, null, Map.of(), null, null, null,
            Duration.ofMinutes(10), Duration.ofSeconds(15), Duration.ofMillis(500), Duration.ofSeconds(20),
            new DemoProperties.Limits(500, 1000, 20, 60, 100), new DemoProperties.Defaults(200, 60, 5, true, 20, 10), 4);
    private final Upstream http = mock(Upstream.class);
    private final JsonMapper json = JsonMapper.builder().build();
    private final PaymentProxy proxy = new PaymentProxy(props, http, json);

    private static Reply reply(int status, String body) {
        return new Reply(status, body, null);
    }

    private static String view() {
        return "{\"paymentCode\":\"" + CODE + "\",\"orderId\":\"" + UUID.randomUUID() + "\",\"status\":\"HELD\",\"amount\":300000,"
                + "\"paymentExpiresAt\":\"2026-12-01T10:00:00Z\",\"categoryId\":\"" + CATEGORY + "\",\"quantity\":2,\"payable\":true}";
    }

    private void directory() throws Exception {
        when(http.get(eq(GATEWAY + "/events"), anyMap())).thenReturn(reply(200,
                "[{\"id\":\"" + EVENT + "\",\"name\":\"Jazz Night\",\"venue\":\"Hall\",\"city\":\"Bandung\",\"startsAt\":\"2026-12-20T12:00:00Z\"}]"));
        when(http.get(eq(GATEWAY + "/events/" + EVENT + "/categories"), anyMap())).thenReturn(reply(200,
                "[{\"id\":\"" + CATEGORY + "\",\"name\":\"Floor\",\"total\":50,\"available\":40,\"price\":150000}]"));
    }

    @Test
    void theCodeIsLookedUpWithThePayersIdAndTheEventAndCategoryNamesAreAdded() throws Exception {
        directory();
        when(http.get(eq(GATEWAY + "/payments/" + CODE), anyMap())).thenReturn(reply(200, view()));

        Proxied shown = proxy.payment(PAYER, "1234 5678-9012 3456");

        assertThat(shown.status()).isEqualTo(200);
        JsonNode body = json.readTree(shown.body());
        assertThat(body.path("amount").asLong()).isEqualTo(300000);
        assertThat(body.path("eventName").asString()).isEqualTo("Jazz Night");
        assertThat(body.path("categoryName").asString()).isEqualTo("Floor");
        assertThat(body.path("city").asString()).isEqualTo("Bandung");
        assertThat(body.path("serverTime").asLong()).isPositive();
        verify(http).get(GATEWAY + "/payments/" + CODE, Map.of("X-Forwarded-For", PAYER));
    }

    @Test
    void theNamesComeFromTheCacheTheSecondTime() throws Exception {
        directory();
        when(http.get(eq(GATEWAY + "/payments/" + CODE), anyMap())).thenReturn(reply(200, view()));

        proxy.payment(PAYER, CODE);
        proxy.payment(PAYER, CODE);

        verify(http).get(eq(GATEWAY + "/events"), anyMap());
    }

    @Test
    void aGatewayFailureWhileNamingStillShowsTheAmountAndDeadline() throws Exception {
        when(http.get(eq(GATEWAY + "/payments/" + CODE), anyMap())).thenReturn(reply(200, view()));
        when(http.get(eq(GATEWAY + "/events"), anyMap())).thenThrow(new IOException("down"));

        Proxied shown = proxy.payment(PAYER, CODE);

        assertThat(shown.status()).isEqualTo(200);
        assertThat(json.readTree(shown.body()).path("amount").asLong()).isEqualTo(300000);
        assertThat(json.readTree(shown.body()).has("eventName")).isFalse();
    }

    @Test
    void aCodeThatIsNotSixteenDigitsIs404WithoutAnyCall() throws Exception {
        for (String bad : new String[] {null, "", "123", "12345678901234567", "abcdabcdabcdabcd", "../orders/x"}) {
            assertThat(proxy.payment(PAYER, bad).status()).as("code %s", bad).isEqualTo(404);
            assertThat(proxy.pay(PAYER, bad, "ok", "k").status()).isEqualTo(404);
        }
        assertThat(proxy.payment(PAYER, "x").body()).contains("No payment with this code");
        verify(http, never()).get(anyString(), anyMap());
        verify(http, never()).post(anyString(), anyString(), anyMap());
    }

    @Test
    void theGatewaysAnswerForAnUnknownCodeAndAGoneCodePassesThrough() throws Exception {
        when(http.get(eq(GATEWAY + "/payments/" + CODE), anyMap())).thenReturn(reply(404, "{\"detail\":\"Payment code not found\"}"));
        when(http.post(eq(GATEWAY + "/payments/" + CODE + "/pay"), anyString(), anyMap()))
                .thenReturn(reply(410, "{\"message\":\"This payment code has expired\"}"));

        assertThat(proxy.payment(PAYER, CODE).status()).isEqualTo(404);
        Proxied gone = proxy.pay(PAYER, CODE, "ok", "k");
        assertThat(gone.status()).isEqualTo(410);
        assertThat(gone.body()).contains("expired");
    }

    @Test
    void payingSendsTheCardsTokenThePayerAndTheKeyOfThatClick() throws Exception {
        when(http.post(anyString(), anyString(), anyMap())).thenReturn(reply(202, "{\"orderId\":\"" + UUID.randomUUID() + "\"}"));

        proxy.pay(PAYER, CODE, "decline", "click-7");
        proxy.pay(PAYER, CODE, "decline", "click-7");

        ArgumentCaptor<Map<String, String>> headers = ArgumentCaptor.captor();
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(http, times(2)).post(eq(GATEWAY + "/payments/" + CODE + "/pay"), body.capture(), headers.capture());
        assertThat(body.getValue()).isEqualTo("{\"card\":\"tok_decline\"}");
        assertThat(headers.getAllValues()).allSatisfy(h -> assertThat(h)
                .containsEntry("X-Forwarded-For", PAYER).containsEntry("Idempotency-Key", "click-7"));
    }

    @Test
    void aMissingKeyIsMadeFreshForEachCall() throws Exception {
        when(http.post(anyString(), anyString(), anyMap())).thenReturn(reply(202, "{}"));

        proxy.pay(PAYER, CODE, "ok", null);
        proxy.pay(PAYER, CODE, "ok", " ");

        ArgumentCaptor<Map<String, String>> headers = ArgumentCaptor.captor();
        verify(http, times(2)).post(anyString(), anyString(), headers.capture());
        String first = headers.getAllValues().get(0).get("Idempotency-Key");
        String second = headers.getAllValues().get(1).get("Idempotency-Key");
        assertThat(first).isNotBlank().isNotEqualTo(second);
    }

    @Test
    void anUnknownCardOrABadKeyIsRefusedBeforeTheGateway() throws Exception {
        assertThatThrownBy(() -> proxy.pay(PAYER, CODE, "gold", "k")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> proxy.pay(PAYER, CODE, null, "k")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> proxy.pay(PAYER, CODE, "ok", "has space\nnewline")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> proxy.pay(PAYER, CODE, "ok", "k".repeat(129))).isInstanceOf(IllegalArgumentException.class);
        verify(http, never()).post(anyString(), anyString(), anyMap());
    }
}
