package io.github.felixsimbolon.rebut.demo.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.felixsimbolon.rebut.demo.DemoProperties;
import io.github.felixsimbolon.rebut.demo.Upstream;
import io.github.felixsimbolon.rebut.demo.Upstream.Reply;
import io.github.felixsimbolon.rebut.demo.admin.AdminProxy.RoomRequest;
import io.github.felixsimbolon.rebut.demo.buy.BuyerProxy.Proxied;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class AdminProxyTests {

    private static final String GATEWAY = "http://gateway:8080";
    private static final String MANAGEMENT = "http://gateway:9081";
    private static final String INVENTORY = "http://inventory:8080";
    private static final UUID EVENT = UUID.randomUUID();
    private static final UUID CATEGORY = UUID.randomUUID();

    private final DemoProperties props = new DemoProperties(GATEWAY, MANAGEMENT, INVENTORY, null, Map.of(), null, null, null,
            Duration.ofMinutes(10), Duration.ofSeconds(15), Duration.ofMillis(500), Duration.ofSeconds(20),
            new DemoProperties.Limits(500, 1000, 20, 60, 100), new DemoProperties.Defaults(200, 60, 5, true, 20, 10), 4);
    private final Upstream http = mock(Upstream.class);
    private final JsonMapper json = JsonMapper.builder().build();
    private final AdminProxy proxy = new AdminProxy(props, http, json);

    private static RoomRequest fixed(Integer rate) {
        return new RoomRequest(rate, null, false, null, null, null);
    }

    private static Reply reply(int status, String body) {
        return new Reply(status, body, null);
    }

    private JsonNode sent(ArgumentCaptor<String> body) {
        return json.readTree(body.getValue());
    }

    @Test
    void creatingAnEventPostsTheTrimmedNameToInventoryAndPassesTheAnswerOn() throws Exception {
        when(http.post(anyString(), anyString(), anyMap())).thenReturn(reply(201, "{\"id\":\"" + EVENT + "\",\"name\":\"Jazz night\"}"));

        Proxied created = proxy.createEvent("  Jazz night ", null);

        assertThat(created.status()).isEqualTo(201);
        assertThat(created.body()).contains("Jazz night");
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(http).post(eq(INVENTORY + "/admin/events"), body.capture(), eq(Map.of()));
        assertThat(sent(body).path("name").asString()).isEqualTo("Jazz night");
    }

    @Test
    void anEmptyNameIsRefusedBeforeInventoryIsAsked() {
        assertThatThrownBy(() -> proxy.createEvent("  ", null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> proxy.createEvent(null, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> proxy.editEvent(EVENT, json.readTree("{\"name\":\"\"}")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> proxy.editEvent(EVENT, json.readTree("{\"name\":null}")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> proxy.editEvent(EVENT, json.readTree("{}"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> proxy.editEvent(EVENT, json.readTree("{\"other\":1}")))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(http);
    }

    @Test
    void renamingAnEventPatchesIt() throws Exception {
        when(http.patch(anyString(), anyString(), anyMap())).thenReturn(reply(200, "{}"));

        assertThat(proxy.editEvent(EVENT, json.readTree("{\"name\":\"Renamed\"}")).status()).isEqualTo(200);

        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(http).patch(eq(INVENTORY + "/admin/events/" + EVENT), body.capture(), eq(Map.of()));
        assertThat(sent(body).path("name").asString()).isEqualTo("Renamed");
        assertThat(sent(body).size()).isEqualTo(1);
    }

    @Test
    void theDetailsOfANewEventGoToInventoryAndNullOnesAreLeftOut() throws Exception {
        when(http.post(anyString(), anyString(), anyMap())).thenReturn(reply(201, "{}"));

        proxy.createEvent("Jazz night", json.readTree("""
                {"name":"ignored","venue":"Gedung Kesenian","city":null,"startsAt":"2027-03-01T19:00:00Z",
                 "description":"An evening of jazz.","unknown":1}"""));

        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(http).post(eq(INVENTORY + "/admin/events"), body.capture(), eq(Map.of()));
        JsonNode sent = sent(body);
        assertThat(sent.path("name").asString()).isEqualTo("Jazz night");
        assertThat(sent.path("venue").asString()).isEqualTo("Gedung Kesenian");
        assertThat(sent.path("startsAt").asString()).isEqualTo("2027-03-01T19:00:00Z");
        assertThat(sent.path("description").asString()).isEqualTo("An evening of jazz.");
        assertThat(sent.has("city")).isFalse();
        assertThat(sent.has("unknown")).isFalse();
    }

    @Test
    void anEditSendsOnlyWhatThePageSentAndKeepsAnExplicitNullToClearAField() throws Exception {
        when(http.patch(anyString(), anyString(), anyMap())).thenReturn(reply(200, "{}"));

        proxy.editEvent(EVENT, json.readTree("{\"city\":\"Bandung\",\"venue\":null,\"unknown\":1}"));

        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(http).patch(eq(INVENTORY + "/admin/events/" + EVENT), body.capture(), eq(Map.of()));
        JsonNode sent = sent(body);
        assertThat(sent.path("city").asString()).isEqualTo("Bandung");
        assertThat(sent.has("venue")).isTrue();
        assertThat(sent.get("venue").isNull()).isTrue();
        assertThat(sent.has("name")).isFalse();
        assertThat(sent.has("description")).isFalse();
        assertThat(sent.has("unknown")).isFalse();
    }

    @Test
    void inventorysRefusalOfALongDetailArrivesWithItsStatus() throws Exception {
        when(http.patch(anyString(), anyString(), anyMap())).thenReturn(reply(400, "{\"detail\":\"too long\"}"));

        Proxied refused = proxy.editEvent(EVENT, json.readTree("{\"description\":\"x\"}"));

        assertThat(refused.status()).isEqualTo(400);
        assertThat(refused.body()).contains("too long");
    }

    @Test
    void deletingAnEventWithAHoldKeepsInventorysStatusAndMessage() throws Exception {
        when(http.delete(INVENTORY + "/admin/events/" + EVENT)).thenReturn(reply(409, "{\"message\":\"A category of this event still has holds\"}"));

        Proxied refused = proxy.deleteEvent(EVENT);

        assertThat(refused.status()).isEqualTo(409);
        assertThat(refused.body()).contains("still has holds");
    }

    @Test
    void aDeletedEventIs204WithNoBody() throws Exception {
        when(http.delete(INVENTORY + "/admin/events/" + EVENT)).thenReturn(reply(204, ""));

        assertThat(proxy.deleteEvent(EVENT).status()).isEqualTo(204);
    }

    @Test
    void creatingAReservedCategorySendsItsLayoutAndNoTotal() throws Exception {
        when(http.post(anyString(), anyString(), anyMap())).thenReturn(reply(201, "{}"));

        proxy.createCategory(EVENT, "Stalls", null, 150000L, new AdminProxy.Layout(4, 10, "Floor"));

        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(http).post(eq(INVENTORY + "/admin/events/" + EVENT + "/categories"), body.capture(), eq(Map.of()));
        JsonNode category = sent(body);
        assertThat(category.has("total")).isFalse();
        assertThat(category.path("layout").path("rows").asInt()).isEqualTo(4);
        assertThat(category.path("layout").path("seatsPerRow").asInt()).isEqualTo(10);
        assertThat(category.path("layout").path("section").asString()).isEqualTo("Floor");
    }

    @Test
    void creatingACategorySendsNameTotalAndPrice() throws Exception {
        when(http.post(anyString(), anyString(), anyMap())).thenReturn(reply(201, "{}"));

        proxy.createCategory(EVENT, "Floor", 50, 150000L, null);

        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(http).post(eq(INVENTORY + "/admin/events/" + EVENT + "/categories"), body.capture(), eq(Map.of()));
        JsonNode category = sent(body);
        assertThat(category.path("name").asString()).isEqualTo("Floor");
        assertThat(category.path("total").asInt()).isEqualTo(50);
        assertThat(category.path("price").asLong()).isEqualTo(150000L);
    }

    @Test
    void aCategoryWithoutAPositiveTotalOrPriceIsRefusedBeforeInventory() {
        assertThatThrownBy(() -> proxy.createCategory(EVENT, "Floor", 0, 10L, null)).hasMessageContaining("total");
        assertThatThrownBy(() -> proxy.createCategory(EVENT, "Floor", null, 10L, null)).hasMessageContaining("total");
        assertThatThrownBy(() -> proxy.createCategory(EVENT, "Floor", 5, 0L, null)).hasMessageContaining("price");
        assertThatThrownBy(() -> proxy.createCategory(EVENT, "Floor", 5, null, null)).hasMessageContaining("price");
        assertThatThrownBy(() -> proxy.createCategory(EVENT, "Floor", null, 10L, new AdminProxy.Layout(0, 5, null)))
                .hasMessageContaining("Rows");
        verifyNoInteractions(http);
    }

    @Test
    void aCategoryChangeSendsOnlyTheFieldsGiven() throws Exception {
        when(http.patch(anyString(), anyString(), anyMap())).thenReturn(reply(200, "{}"));

        proxy.updateCategory(CATEGORY, null, 175000L, null);

        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(http).patch(eq(INVENTORY + "/admin/categories/" + CATEGORY), body.capture(), eq(Map.of()));
        JsonNode change = sent(body);
        assertThat(change.has("price")).isTrue();
        assertThat(change.has("name")).isFalse();
        assertThat(change.has("total")).isFalse();
    }

    @Test
    void aChangeWithNothingInItIsRefused() throws Exception {
        assertThatThrownBy(() -> proxy.updateCategory(CATEGORY, null, null, null)).isInstanceOf(IllegalArgumentException.class);
        verify(http, never()).patch(anyString(), anyString(), anyMap());
    }

    @Test
    void aTotalBelowWhatIsHeldComesBackAs409WithInventorysWords() throws Exception {
        when(http.patch(anyString(), anyString(), anyMap()))
                .thenReturn(reply(409, "{\"message\":\"The total cannot go below the tickets held or sold\"}"));

        Proxied refused = proxy.updateCategory(CATEGORY, null, null, 1);

        assertThat(refused.status()).isEqualTo(409);
        assertThat(json.readTree(refused.body()).path("message").asString()).contains("cannot go below");
    }

    @Test
    void deletingACategoryPassesTheStatusThrough() throws Exception {
        when(http.delete(INVENTORY + "/admin/categories/" + CATEGORY)).thenReturn(reply(409, "{\"message\":\"has holds\"}"));

        assertThat(proxy.deleteCategory(CATEGORY).status()).isEqualTo(409);
    }

    @Test
    void theSummaryComesFromInventoryAndTheListsFromTheGatewayWithTheReadersAddress() throws Exception {
        when(http.get(anyString(), anyMap())).thenReturn(reply(200, "[]"));

        proxy.summary(EVENT);
        proxy.categories("203.0.113.5", EVENT);
        proxy.events("203.0.113.5");

        verify(http).get(INVENTORY + "/admin/events/" + EVENT + "/summary", Map.of());
        verify(http).get(GATEWAY + "/events/" + EVENT + "/categories", Map.of("X-Forwarded-For", "203.0.113.5"));
        verify(http).get(GATEWAY + "/events", Map.of("X-Forwarded-For", "203.0.113.5"));
    }

    @Test
    void aRoomThatIsNotOpenReadsAsClosedNotAsAnError() throws Exception {
        when(http.get(eq(MANAGEMENT + "/actuator/waitingroom/" + EVENT), anyMap()))
                .thenReturn(reply(404, "{\"error\":\"No open waiting room for event\"}"));

        Proxied room = proxy.room(EVENT);

        assertThat(room.status()).isEqualTo(200);
        assertThat(json.readTree(room.body()).path("open").asBoolean(true)).isFalse();
    }

    @Test
    void anOpenRoomIsPassedOn() throws Exception {
        when(http.get(eq(MANAGEMENT + "/actuator/waitingroom/" + EVENT), anyMap()))
                .thenReturn(reply(200, "{\"open\":true,\"rate\":20,\"queued\":3,\"admitted\":1,\"soldOut\":false}"));

        assertThat(json.readTree(proxy.room(EVENT).body()).path("rate").asInt()).isEqualTo(20);
    }

    @Test
    void openingARoomPostsTheRateToTheManagementPort() throws Exception {
        when(http.post(anyString(), anyString(), anyMap())).thenReturn(reply(200, "{\"open\":true,\"rate\":15}"));

        assertThat(proxy.openRoom(EVENT, fixed(15)).status()).isEqualTo(200);

        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(http).post(eq(MANAGEMENT + "/actuator/waitingroom/" + EVENT), body.capture(), eq(Map.of()));
        assertThat(sent(body).path("rate").asInt()).isEqualTo(15);
        assertThat(sent(body).has("mode")).isFalse();
        assertThat(sent(body).has("opensAt")).isFalse();
    }

    @Test
    void theOpeningTimeAndTheAdaptiveLimitsArePassedThrough() throws Exception {
        when(http.post(anyString(), anyString(), anyMap())).thenReturn(reply(200, "{\"open\":true}"));

        proxy.openRoom(EVENT, new RoomRequest(10, "2027-01-31T12:00:00Z", true, 2, 40, 750L));

        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(http).post(eq(MANAGEMENT + "/actuator/waitingroom/" + EVENT), body.capture(), eq(Map.of()));
        assertThat(sent(body).path("opensAt").asString()).isEqualTo("2027-01-31T12:00:00Z");
        assertThat(sent(body).path("mode").asString()).isEqualTo("ADAPTIVE");
        assertThat(sent(body).path("minRate").asInt()).isEqualTo(2);
        assertThat(sent(body).path("maxRate").asInt()).isEqualTo(40);
        assertThat(sent(body).path("targetP95").asString()).isEqualTo("750ms");
    }

    @Test
    void adaptiveLimitsThatWouldLeaveTheDemosLimitAreRefused() {
        assertThatThrownBy(() -> proxy.openRoom(EVENT, new RoomRequest(10, null, true, 2, 101, null)))
                .hasMessageContaining("highest rate <= 100");
        assertThatThrownBy(() -> proxy.openRoom(EVENT, new RoomRequest(10, null, true, 11, 40, null)))
                .hasMessageContaining("lowest rate <= starting rate");
        assertThatThrownBy(() -> proxy.openRoom(EVENT, new RoomRequest(10, null, true, null, null, null)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> proxy.openRoom(EVENT, new RoomRequest(10, null, true, 1, 40, 0L)))
                .hasMessageContaining("at least 1 millisecond");
        verifyNoInteractions(http);
    }

    @Test
    void aRateOutsideTheDemosLimitIsRefused() {
        assertThatThrownBy(() -> proxy.openRoom(EVENT, fixed(0))).hasMessageContaining("between 1 and 100");
        assertThatThrownBy(() -> proxy.openRoom(EVENT, fixed(101))).hasMessageContaining("between 1 and 100");
        assertThatThrownBy(() -> proxy.openRoom(EVENT, fixed(null))).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(http);
    }

    @Test
    void theGatewaysErrorFieldBecomesTheMessageTheOtherAnswersUse() throws Exception {
        when(http.post(anyString(), anyString(), anyMap()))
                .thenReturn(reply(409, "{\"error\":\"The event has no categories, so there is nothing to put behind a room\"}"));

        Proxied refused = proxy.openRoom(EVENT, fixed(10));

        assertThat(refused.status()).isEqualTo(409);
        assertThat(json.readTree(refused.body()).path("message").asString()).contains("no categories");
    }

    @Test
    void aManagementAnswerThatIsNotJsonStillGivesAMessage() throws Exception {
        when(http.post(anyString(), anyString(), anyMap())).thenReturn(reply(502, "<html>bad gateway</html>"));

        Proxied refused = proxy.openRoom(EVENT, fixed(10));

        assertThat(refused.status()).isEqualTo(502);
        assertThat(json.readTree(refused.body()).path("message").asString()).contains("502");
    }

    @Test
    void closingARoomThatWasNeverOpenIsFine() throws Exception {
        when(http.delete(MANAGEMENT + "/actuator/waitingroom/" + EVENT)).thenReturn(reply(404, "{\"error\":\"none\"}"));

        Proxied closed = proxy.closeRoom(EVENT);

        assertThat(closed.status()).isEqualTo(200);
        assertThat(json.readTree(closed.body()).path("open").asBoolean(true)).isFalse();
    }

    @Test
    void closingAnOpenRoomPassesTheAnswerOn() throws Exception {
        when(http.delete(MANAGEMENT + "/actuator/waitingroom/" + EVENT)).thenReturn(reply(200, "{\"open\":false}"));

        assertThat(proxy.closeRoom(EVENT).status()).isEqualTo(200);
    }
}
