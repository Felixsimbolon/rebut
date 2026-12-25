package io.github.felixsimbolon.rebut.demo.buy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.felixsimbolon.rebut.demo.Backend;
import io.github.felixsimbolon.rebut.demo.DemoProperties;
import io.github.felixsimbolon.rebut.demo.Upstream;
import io.github.felixsimbolon.rebut.demo.Upstream.Reply;
import io.github.felixsimbolon.rebut.demo.buy.BuyerProxy.Place;
import io.github.felixsimbolon.rebut.demo.buy.BuyerProxy.Proxied;
import io.github.felixsimbolon.rebut.demo.rush.EventLog;
import io.github.felixsimbolon.rebut.demo.rush.OrderRecord;
import io.github.felixsimbolon.rebut.demo.rush.RushDriver;
import io.github.felixsimbolon.rebut.demo.rush.RushRequest;
import io.github.felixsimbolon.rebut.demo.rush.RushRun;
import io.github.felixsimbolon.rebut.demo.rush.RushRun.CategoryRef;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

class BuyerProxyTests {

    private static final String GATEWAY = "http://gateway:8080";
    private static final String VISITOR = "abcd1234efgh5678";
    private static final Buyer BUYER = new Buyer("you-" + VISITOR, () -> "token-1");
    private static final Map<String, String> WHO = Map.of("Authorization", "Bearer token-1");
    private static final String ADDRESS = "203.0.113.5";
    private static final Map<String, String> FROM = Map.of("X-Forwarded-For", ADDRESS);
    private static final UUID EVENT = UUID.randomUUID();
    private static final UUID NORTH = UUID.randomUUID();
    private static final UUID ORDER = UUID.randomUUID();

    private final DemoProperties props = new DemoProperties(GATEWAY, null, null, null, Map.of(), null, null, null,
            Duration.ofMinutes(10), Duration.ofSeconds(15), Duration.ofMillis(500), Duration.ofSeconds(20),
            new DemoProperties.Limits(500, 1000, 20, 60, 100), new DemoProperties.Defaults(200, 60, 5, true, 20, 10), 4);
    private final Upstream http = mock(Upstream.class);
    private final Backend backend = mock(Backend.class);
    private final RushDriver driver = mock(RushDriver.class);
    private final JsonMapper json = JsonMapper.builder().build();
    private RushRun run;
    private BuyerProxy proxy;

    @BeforeEach
    void setUp() {
        run = new RushRun("r1", EVENT, new RushRequest(10, 60, 0, true, 20, 5), List.of(new CategoryRef(NORTH, "North stand", 30)));
        when(driver.current()).thenReturn(run);
        proxy = new BuyerProxy(props, http, backend, driver, json, new EventLog(), Duration.ofMillis(20));
    }

    private static Reply reply(int status, String body) {
        return new Reply(status, body, null);
    }

    private static Place place(int quantity, String token) {
        return new Place(NORTH, quantity, token, "key-1", null);
    }

    private static String accepted() {
        return "{\"orderId\":\"" + ORDER + "\",\"status\":\"PENDING\"}";
    }

    @Test
    void joiningAsksTheQueueOfTheCurrentEventUnderTheVisitorsOwnBuyerId() throws Exception {
        when(http.post(anyString(), isNull(), anyMap())).thenReturn(reply(200, "{\"status\":\"WAITING\",\"position\":3}"));

        Proxied joined = proxy.join(BUYER);

        assertThat(joined.status()).isEqualTo(200);
        assertThat(joined.body()).contains("WAITING");
        verify(http).post(eq(GATEWAY + "/events/" + EVENT + "/queue"), isNull(), eq(WHO));
    }

    @Test
    void pollingTheQueueReadsThePlaceOfTheSameBuyer() throws Exception {
        when(http.get(anyString(), anyMap())).thenReturn(reply(200, "{\"status\":\"ADMITTED\",\"admissionToken\":\"t\"}"));

        proxy.queuePlace(BUYER);

        verify(http).get(GATEWAY + "/events/" + EVENT + "/queue/me", WHO);
    }

    @Test
    void withoutAnEventTheCallsAskForARushFirst() {
        when(driver.current()).thenReturn(null);

        assertThatThrownBy(() -> proxy.join(BUYER)).isInstanceOf(IllegalStateException.class).hasMessageContaining("Start a rush");
        assertThatThrownBy(() -> proxy.place(BUYER, place(1, null))).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aVisitorIdThatIsNotAnIdIsRefusedBeforeAnyCall() throws Exception {
        for (String bad : new String[] {null, "", "short", "has space in it!", "x".repeat(65), "a/../b/../cccc"}) {
            assertThatThrownBy(() -> BuyerProxy.visitorBuyer(bad)).isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(BuyerProxy.visitorBuyer(VISITOR)).isEqualTo(BUYER.id());
    }

    @Test
    void anOrderSendsTheTokenTheKeyAndTheBuyerIdAndIsTrackedAsTheVisitors() throws Exception {
        when(http.post(contains("/orders"), anyString(), anyMap())).thenReturn(reply(202, accepted()));
        when(http.get(anyString(), anyMap())).thenReturn(reply(200, "{\"status\":\"PENDING\"}"));

        Proxied placed = proxy.place(BUYER, place(2, "token-1"));

        assertThat(placed.status()).isEqualTo(202);
        ArgumentCaptor<Map<String, String>> headers = ArgumentCaptor.captor();
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(http).post(eq(GATEWAY + "/orders"), body.capture(), headers.capture());
        assertThat(headers.getValue()).containsEntry("Authorization", "Bearer token-1").containsEntry("Idempotency-Key", "key-1")
                .containsEntry("X-Admission-Token", "token-1");
        assertThat(body.getValue()).contains(NORTH.toString()).contains("\"quantity\":2");
        OrderRecord tracked = run.orders.get(ORDER);
        assertThat(tracked.visitor).isTrue();
        assertThat(tracked.quantity).isEqualTo(2);
        assertThat(run.visitorOrders.view().accepted()).isEqualTo(1);
    }

    private Place withEmail(String email) {
        return new Place(NORTH, 1, null, "key-1", email);
    }

    private String orderBodyFor(String email) throws Exception {
        when(http.post(contains("/orders"), anyString(), anyMap())).thenReturn(reply(202, accepted()));
        when(http.get(anyString(), anyMap())).thenReturn(reply(200, "{\"status\":\"PENDING\"}"));
        proxy.place(BUYER, withEmail(email));
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(http).post(eq(GATEWAY + "/orders"), body.capture(), anyMap());
        return body.getValue();
    }

    @Test
    void anAddressGoesToOrderInTheBodyAndIsTrimmed() throws Exception {
        String body = orderBodyFor("  visitor@example.com ");

        assertThat(json.readTree(body).path("email").asString()).isEqualTo("visitor@example.com");
        assertThat(json.readTree(body).path("quantity").asInt()).isEqualTo(1);
    }

    @Test
    void noAddressLeavesTheFieldOut() throws Exception {
        assertThat(json.readTree(orderBodyFor(null)).has("email")).isFalse();
    }

    @Test
    void aBlankAddressIsTheSameAsNone() throws Exception {
        assertThat(json.readTree(orderBodyFor("   ")).has("email")).isFalse();
    }

    @Test
    void anAddressThatDoesNotLookLikeOneIsRefusedBeforeTheGatewayAndTheMessageDoesNotRepeatIt() throws Exception {
        for (String bad : new String[] {"visitor", "visitor@", "visitor@example", "a b@example.com", "a@b@example.com",
                "x".repeat(250) + "@b.co"}) {
            assertThatThrownBy(() -> proxy.place(BUYER, withEmail(bad)))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("does not look like an email address")
                    .hasMessageNotContaining(bad);
        }
        verify(http, never()).post(contains("/orders"), anyString(), anyMap());
    }

    @Test
    void anOrderWithoutATokenLeavesTheTokenHeaderOut() throws Exception {
        when(http.post(contains("/orders"), anyString(), anyMap())).thenReturn(reply(202, accepted()));
        when(http.get(anyString(), anyMap())).thenReturn(reply(200, "{\"status\":\"PENDING\"}"));

        proxy.place(BUYER, place(1, null));

        ArgumentCaptor<Map<String, String>> headers = ArgumentCaptor.captor();
        verify(http).post(eq(GATEWAY + "/orders"), anyString(), headers.capture());
        assertThat(headers.getValue()).doesNotContainKey("X-Admission-Token");
    }

    @Test
    void aRateLimitedOrderComesBackWithItsRetryAfterAndLeavesNoOrder() throws Exception {
        when(http.post(contains("/orders"), anyString(), anyMap()))
                .thenReturn(new Reply(429, "{\"detail\":\"Too many requests, retry later\"}", 4L));

        Proxied placed = proxy.place(BUYER, place(1, null));

        assertThat(placed.status()).isEqualTo(429);
        assertThat(placed.retryAfter()).isEqualTo(4L);
        assertThat(run.orders).isEmpty();
        assertThat(run.visitorOrders.view().limited()).isEqualTo(1);
        assertThat(run.buyerOrders.view().limited()).isZero();
    }

    @Test
    void aSoldOutAnswerPassesThroughWithoutAnOrder() throws Exception {
        when(http.post(contains("/orders"), anyString(), anyMap()))
                .thenReturn(reply(409, "{\"title\":\"Sold out\",\"orderStatus\":\"SOLD_OUT\"}"));

        Proxied placed = proxy.place(BUYER, place(1, null));

        assertThat(placed.status()).isEqualTo(409);
        assertThat(placed.body()).contains("SOLD_OUT");
        assertThat(run.orders).isEmpty();
    }

    @Test
    void badOrdersAreRefusedBeforeTheGatewayIsAsked() throws Exception {
        assertThatThrownBy(() -> proxy.place(BUYER, place(0, null))).hasMessageContaining("between 1 and 4");
        assertThatThrownBy(() -> proxy.place(BUYER, place(5, null))).hasMessageContaining("between 1 and 4");
        assertThatThrownBy(() -> proxy.place(BUYER, new Place(NORTH, null, null, "k", null))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> proxy.place(BUYER, new Place(NORTH, 1, null, " ", null))).hasMessageContaining("idempotency");
        assertThatThrownBy(() -> proxy.place(BUYER, new Place(NORTH, 1, null, "k".repeat(129), null))).hasMessageContaining("idempotency");
        assertThatThrownBy(() -> proxy.place(BUYER, new Place(UUID.randomUUID(), 1, null, "k", null)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("current event");
        assertThatThrownBy(() -> proxy.place(BUYER, new Place(null, 1, null, "k", null))).isInstanceOf(IllegalStateException.class);
        verify(http, never()).post(contains("/orders"), anyString(), anyMap());
    }

    @Test
    void theSameKeyAnsweredWithTheSameOrderKeepsOneRecord() throws Exception {
        when(http.post(contains("/orders"), anyString(), anyMap())).thenReturn(reply(202, accepted()));
        when(http.get(anyString(), anyMap())).thenReturn(reply(200, "{\"status\":\"HELD\"}"));

        proxy.place(BUYER, place(1, null));
        OrderRecord first = run.orders.get(ORDER);
        proxy.place(BUYER, place(1, null));

        assertThat(run.orders).hasSize(1);
        assertThat(run.orders.get(ORDER)).isSameAs(first);
        assertThat(run.visitorOrders.view().accepted()).isEqualTo(2);
    }

    @Test
    void theFollowerKeepsTheOrderCurrentUntilItSettles() throws Exception {
        when(http.post(contains("/orders"), anyString(), anyMap())).thenReturn(reply(202, accepted()));
        when(http.get(eq(GATEWAY + "/orders/" + ORDER), anyMap()))
                .thenReturn(reply(200, "{\"status\":\"HELD\"}"), reply(200, "{\"status\":\"PAYING\"}"),
                        reply(200, "{\"status\":\"CONFIRMED\"}"));

        proxy.place(BUYER, place(1, null));

        await().atMost(Duration.ofSeconds(5)).until(() -> "CONFIRMED".equals(run.orders.get(ORDER).status()));
        assertThat(run.orders.get(ORDER).finalAtNanos()).isNotZero();
        Thread.sleep(150);
        verify(http, times(3)).get(eq(GATEWAY + "/orders/" + ORDER), eq(WHO));
    }

    @Test
    void anExpiredOrderIsFollowedWhileTheBankHoldsACharge() throws Exception {
        when(http.post(contains("/orders"), anyString(), anyMap())).thenReturn(reply(202, accepted()));
        when(http.get(eq(GATEWAY + "/orders/" + ORDER), anyMap())).thenReturn(reply(200, "{\"status\":\"EXPIRED\"}"),
                reply(200, "{\"status\":\"EXPIRED\"}"), reply(200, "{\"status\":\"REFUNDED\"}"));
        when(backend.charges()).thenReturn(Map.of(ORDER.toString(), "CHARGED"));

        proxy.place(BUYER, place(1, null));

        await().atMost(Duration.ofSeconds(5)).until(() -> "REFUNDED".equals(run.orders.get(ORDER).status()));
    }

    @Test
    void readingAnOrderAddsThisDemosClockToTheGatewaysAnswer() throws Exception {
        when(http.get(eq(GATEWAY + "/orders/" + ORDER), anyMap()))
                .thenReturn(reply(200, "{\"orderId\":\"" + ORDER + "\",\"status\":\"HELD\",\"holdExpiresAt\":\"2026-11-24T10:10:00Z\"}"));

        Proxied read = proxy.order(BUYER, ORDER);

        assertThat(read.status()).isEqualTo(200);
        assertThat(json.readTree(read.body()).path("status").asString()).isEqualTo("HELD");
        assertThat(json.readTree(read.body()).path("serverTime").asLong()).isPositive();
    }

    @Test
    void anOrderThatIsNotThisVisitorsIsAnswered404ByTheGatewayAndPassedOn() throws Exception {
        when(http.get(anyString(), anyMap())).thenReturn(reply(404, "{\"detail\":\"not found\"}"));

        assertThat(proxy.order(BUYER, ORDER).status()).isEqualTo(404);
    }

    @Test
    void eachCardIsSentAsItsBankToken() throws Exception {
        Map<String, String> tokens = Map.of("ok", "tok_ok", "decline", "tok_decline", "slow", "tok_slow", "no_reply", "tok_no_reply");
        when(http.post(contains("/pay"), anyString(), anyMap())).thenReturn(reply(202, accepted()));

        for (Map.Entry<String, String> card : tokens.entrySet()) {
            UUID order = UUID.randomUUID();
            proxy.pay(BUYER, order, card.getKey());
            verify(http).post(eq(GATEWAY + "/orders/" + order + "/pay"), contains(card.getValue()), eq(WHO));
        }
    }

    @Test
    void anUnknownCardIsRefusedAndNothingIsSent() throws Exception {
        assertThatThrownBy(() -> proxy.pay(BUYER, ORDER, "tok_ok")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> proxy.pay(BUYER, ORDER, null)).isInstanceOf(IllegalArgumentException.class);
        verify(http, never()).post(contains("/pay"), anyString(), anyMap());
    }

    @Test
    void aSecondPayForTheSameOrderIsRefusedAndNeverReachesTheGateway() throws Exception {
        when(http.post(contains("/pay"), anyString(), anyMap())).thenReturn(reply(202, accepted()));

        proxy.pay(BUYER, ORDER, "ok");

        assertThatThrownBy(() -> proxy.pay(BUYER, ORDER, "decline")).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("already");
        verify(http, times(1)).post(contains("/pay"), anyString(), anyMap());
    }

    @Test
    void aPayThatTheGatewayDidNotAcceptCanBeTriedAgain() throws Exception {
        when(http.post(contains("/pay"), anyString(), anyMap())).thenReturn(new Reply(429, "{}", 2L), reply(202, accepted()));

        assertThat(proxy.pay(BUYER, ORDER, "ok").status()).isEqualTo(429);
        assertThat(proxy.pay(BUYER, ORDER, "ok").status()).isEqualTo(202);
    }

    @Test
    void aPayThatCouldNotBeSentCanBeTriedAgain() throws Exception {
        when(http.post(contains("/pay"), anyString(), anyMap())).thenThrow(new IOException("connection refused"))
                .thenReturn(reply(202, accepted()));

        assertThatThrownBy(() -> proxy.pay(BUYER, ORDER, "ok")).isInstanceOf(IOException.class);
        assertThat(proxy.pay(BUYER, ORDER, "ok").status()).isEqualTo(202);
    }

    private static final UUID OTHER_EVENT = UUID.randomUUID();
    private static final UUID FLOOR = UUID.randomUUID();

    @Test
    void theStoreListsEventsAndCategoriesWithTheVisitorsAddressAndNoToken() throws Exception {
        when(http.get(anyString(), anyMap())).thenReturn(reply(200, "[]"));

        proxy.events(ADDRESS);
        proxy.categories(ADDRESS, OTHER_EVENT);

        verify(http).get(GATEWAY + "/events", FROM);
        verify(http).get(GATEWAY + "/events/" + OTHER_EVENT + "/categories", FROM);
    }

    @Test
    void oneEventIsReadWithTheVisitorsAddress() throws Exception {
        when(http.get(anyString(), anyMap())).thenReturn(reply(200, "{\"venue\":\"Hall\"}"));

        Proxied event = proxy.event(ADDRESS, OTHER_EVENT);

        assertThat(event.status()).isEqualTo(200);
        assertThat(event.body()).contains("Hall");
        verify(http).get(GATEWAY + "/events/" + OTHER_EVENT, FROM);
    }

    @Test
    void anUnknownEventKeepsTheGatewaysNotFound() throws Exception {
        when(http.get(anyString(), anyMap())).thenReturn(reply(404, "{\"status\":404}"));

        assertThat(proxy.event(ADDRESS, OTHER_EVENT).status()).isEqualTo(404);
    }

    @Test
    void theQueueOfAnyEventCanBeJoinedAndPolledWithoutARush() throws Exception {
        when(driver.current()).thenReturn(null);
        when(http.post(anyString(), isNull(), anyMap())).thenReturn(reply(200, "{\"status\":\"CLOSED\"}"));
        when(http.get(anyString(), anyMap())).thenReturn(reply(200, "{\"status\":\"WAITING\"}"));

        proxy.join(BUYER, OTHER_EVENT);
        proxy.queuePlace(BUYER, OTHER_EVENT);

        verify(http).post(GATEWAY + "/events/" + OTHER_EVENT + "/queue", null, WHO);
        verify(http).get(GATEWAY + "/events/" + OTHER_EVENT + "/queue/me", WHO);

        proxy.draw(BUYER, OTHER_EVENT);
        verify(http).get(GATEWAY + "/events/" + OTHER_EVENT + "/queue/draw", WHO);
        proxy.draw(ADDRESS, OTHER_EVENT);
        verify(http).get(GATEWAY + "/events/" + OTHER_EVENT + "/queue/draw", FROM);
    }

    @Test
    void anOrderOnAnotherEventGoesToTheGatewayAndIsNotTrackedByTheRush() throws Exception {
        when(http.post(contains("/orders"), anyString(), anyMap())).thenReturn(reply(202, accepted()));

        Proxied placed = proxy.place(BUYER, OTHER_EVENT, new Place(FLOOR, 2, null, "key-2", null));

        assertThat(placed.status()).isEqualTo(202);
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(http).post(eq(GATEWAY + "/orders"), body.capture(), anyMap());
        assertThat(body.getValue()).contains(FLOOR.toString());
        assertThat(run.orders).isEmpty();
        assertThat(run.visitorOrders.view().accepted()).isZero();
        verify(http, never()).get(anyString(), anyMap());
    }

    @Test
    void namedSeatsGoToOrderAndGiveTheQuantity() throws Exception {
        when(http.post(contains("/orders"), anyString(), anyMap())).thenReturn(reply(202, accepted()));
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();

        proxy.place(BUYER, OTHER_EVENT, new Place(FLOOR, null, null, "key-4", null, List.of(first, second), null, null));
        proxy.place(BUYER, OTHER_EVENT, new Place(FLOOR, 3, null, "key-5", null, null, true, false));

        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(http, times(2)).post(eq(GATEWAY + "/orders"), body.capture(), anyMap());
        assertThat(body.getAllValues().get(0)).contains("\"quantity\":2", first.toString(), second.toString())
                .doesNotContain("together");
        assertThat(body.getAllValues().get(1)).contains("\"quantity\":3", "\"bestAvailable\":true", "\"together\":false")
                .doesNotContain("seatIds");
        assertThatThrownBy(() -> proxy.place(BUYER, OTHER_EVENT,
                new Place(FLOOR, null, null, "k", null, List.of(first, first), null, null)))
                .hasMessageContaining("seat once");
    }

    @Test
    void anOrderOnTheRushsEventIsTrackedLikeThePanelsOrders() throws Exception {
        when(http.post(contains("/orders"), anyString(), anyMap())).thenReturn(reply(202, accepted()));
        when(http.get(anyString(), anyMap())).thenReturn(reply(200, "{\"status\":\"HELD\"}"));

        proxy.place(BUYER, EVENT, new Place(FLOOR, 1, null, "key-3", null));

        assertThat(run.orders.get(ORDER).visitor).isTrue();
        assertThat(run.visitorOrders.view().accepted()).isEqualTo(1);
    }

    @Test
    void theStoreOrderStillRefusesBadInputBeforeTheGateway() throws Exception {
        assertThatThrownBy(() -> proxy.place(BUYER, OTHER_EVENT, new Place(FLOOR, 5, null, "k", null)))
                .hasMessageContaining("between 1 and 4");
        assertThatThrownBy(() -> proxy.place(BUYER, OTHER_EVENT, new Place(null, 1, null, "k", null)))
                .isInstanceOf(IllegalStateException.class);
        verify(http, never()).post(contains("/orders"), anyString(), anyMap());
    }

    @Test
    void myOrdersAreReadFromTheGatewayUnderTheVisitorsBuyerId() throws Exception {
        when(http.get(anyString(), anyMap())).thenReturn(reply(200, "[{\"orderId\":\"" + ORDER + "\",\"status\":\"HELD\"}]"));

        Proxied mine = proxy.orders(BUYER);

        assertThat(mine.status()).isEqualTo(200);
        assertThat(mine.body()).contains("HELD");
        verify(http).get(GATEWAY + "/orders", WHO);
    }

    @Test
    void cancellingPostsToTheOrdersCancelAndPassesTheAnswerOn() throws Exception {
        when(http.post(anyString(), isNull(), anyMap())).thenReturn(reply(200, "{\"status\":\"CANCELLED\"}"));

        Proxied cancelled = proxy.cancel(BUYER, ORDER);

        assertThat(cancelled.status()).isEqualTo(200);
        assertThat(cancelled.body()).contains("CANCELLED");
        verify(http).post(GATEWAY + "/orders/" + ORDER + "/cancel", null, WHO);
    }

    @Test
    void aCancelThatCameTooLateKeepsTheGatewaysStatusAndMessage() throws Exception {
        when(http.post(anyString(), isNull(), anyMap())).thenReturn(reply(409, "{\"message\":\"Only a held order can be cancelled\"}"));

        Proxied refused = proxy.cancel(BUYER, ORDER);

        assertThat(refused.status()).isEqualTo(409);
        assertThat(refused.body()).contains("Only a held order");
    }

    @Test
    void aCancelOfAnotherBuyersOrderIs404FromTheGatewayAndPassedOn() throws Exception {
        when(http.post(anyString(), isNull(), anyMap())).thenReturn(reply(404, "{}"));

        assertThat(proxy.cancel(BUYER, ORDER).status()).isEqualTo(404);
    }
}
