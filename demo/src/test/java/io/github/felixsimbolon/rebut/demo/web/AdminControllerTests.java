package io.github.felixsimbolon.rebut.demo.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.felixsimbolon.rebut.demo.admin.AdminProxy;
import io.github.felixsimbolon.rebut.demo.admin.AdminProxy.RoomRequest;
import io.github.felixsimbolon.rebut.demo.buy.BuyerProxy.Proxied;
import java.io.IOException;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.JsonNode;

class AdminControllerTests {

    private static final UUID EVENT = UUID.randomUUID();
    private static final UUID CATEGORY = UUID.randomUUID();

    private final AdminProxy proxy = mock(AdminProxy.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new AdminController(proxy)).build();

    @Test
    void aRefusalFromInventoryKeepsItsStatusAndItsMessage() throws Exception {
        when(proxy.deleteEvent(EVENT)).thenReturn(new Proxied(409, "{\"message\":\"A category of this event still has holds\"}", null));

        mvc.perform(delete("/api/admin/events/" + EVENT))
                .andExpect(status().isConflict())
                .andExpect(content().json("{\"message\":\"A category of this event still has holds\"}"));
    }

    @Test
    void aDeletedEventAnswers204() throws Exception {
        when(proxy.deleteEvent(EVENT)).thenReturn(new Proxied(204, "", null));

        mvc.perform(delete("/api/admin/events/" + EVENT)).andExpect(status().isNoContent());
    }

    @Test
    void everyBodyReachesTheProxyWithItsFieldsSplitOut() throws Exception {
        when(proxy.createCategory(EVENT, "Floor", 50, 150000L, null)).thenReturn(new Proxied(201, "{}", null));
        when(proxy.updateCategory(CATEGORY, "VIP", null, 10)).thenReturn(new Proxied(200, "{}", null));
        when(proxy.createEvent(eq("Jazz"), any())).thenReturn(new Proxied(201, "{}", null));
        when(proxy.editEvent(eq(EVENT), any())).thenReturn(new Proxied(200, "{}", null));

        mvc.perform(post("/api/admin/events/" + EVENT + "/categories").contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Floor\",\"total\":50,\"price\":150000}")).andExpect(status().isCreated());
        mvc.perform(patch("/api/admin/categories/" + CATEGORY).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"VIP\",\"total\":10}")).andExpect(status().isOk());
        mvc.perform(post("/api/admin/events").contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Jazz\"}"))
                .andExpect(status().isCreated());
        mvc.perform(patch("/api/admin/events/" + EVENT).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Blues\"}"))
                .andExpect(status().isOk());
    }

    @Test
    void theDetailsOfAnEventReachTheProxyAsTheRawBodySoNullStaysDifferentFromMissing() throws Exception {
        ArgumentCaptor<JsonNode> created = ArgumentCaptor.forClass(JsonNode.class);
        ArgumentCaptor<JsonNode> edited = ArgumentCaptor.forClass(JsonNode.class);
        when(proxy.createEvent(eq("Jazz"), created.capture())).thenReturn(new Proxied(201, "{}", null));
        when(proxy.editEvent(eq(EVENT), edited.capture())).thenReturn(new Proxied(200, "{}", null));

        mvc.perform(post("/api/admin/events").contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Jazz\",\"venue\":\"Hall\",\"startsAt\":\"2027-03-01T19:00:00Z\"}"))
                .andExpect(status().isCreated());
        mvc.perform(patch("/api/admin/events/" + EVENT).contentType(MediaType.APPLICATION_JSON)
                .content("{\"city\":null,\"description\":\"Loud\"}")).andExpect(status().isOk());

        assertThat(created.getValue().path("venue").asString()).isEqualTo("Hall");
        assertThat(created.getValue().path("startsAt").asString()).isEqualTo("2027-03-01T19:00:00Z");
        assertThat(edited.getValue().has("city")).isTrue();
        assertThat(edited.getValue().get("city").isNull()).isTrue();
        assertThat(edited.getValue().has("venue")).isFalse();
    }

    @Test
    void aNewEventWithoutANameIs400() throws Exception {
        when(proxy.createEvent(isNull(), any())).thenThrow(new IllegalArgumentException("The name cannot be empty"));

        mvc.perform(post("/api/admin/events").contentType(MediaType.APPLICATION_JSON).content("{\"venue\":\"Hall\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void refusedInputIs400AndAnUnreachableServiceIs502() throws Exception {
        when(proxy.createEvent(any(), any())).thenThrow(new IllegalArgumentException("The name cannot be empty"));
        when(proxy.summary(EVENT)).thenThrow(new IOException("connection refused"));

        mvc.perform(post("/api/admin/events").contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/admin/events/" + EVENT + "/summary")).andExpect(status().isBadGateway());
    }

    @Test
    void theListsAreReadWithTheAdminsAddress() throws Exception {
        when(proxy.events("127.0.0.1")).thenReturn(new Proxied(200, "[]", null));
        when(proxy.categories("127.0.0.1", EVENT)).thenReturn(new Proxied(200, "[]", null));

        mvc.perform(get("/api/admin/events")).andExpect(status().isOk());
        mvc.perform(get("/api/admin/events/" + EVENT + "/categories")).andExpect(status().isOk());
    }

    @Test
    void theRoomIsOpenedOrClosedByTheOpenField() throws Exception {
        when(proxy.openRoom(EVENT, new RoomRequest(25, null, false, null, null, null))).thenReturn(new Proxied(200, "{\"open\":true}", null));
        when(proxy.closeRoom(EVENT)).thenReturn(new Proxied(200, "{\"open\":false}", null));

        mvc.perform(put("/api/admin/events/" + EVENT + "/room").contentType(MediaType.APPLICATION_JSON)
                .content("{\"open\":true,\"rate\":25}")).andExpect(status().isOk()).andExpect(content().json("{\"open\":true}"));
        mvc.perform(put("/api/admin/events/" + EVENT + "/room").contentType(MediaType.APPLICATION_JSON)
                .content("{\"open\":false}")).andExpect(status().isOk()).andExpect(content().json("{\"open\":false}"));
        verify(proxy).closeRoom(EVENT);
    }

    @Test
    void aRoomBodyWithoutOpenIs400() throws Exception {
        mvc.perform(put("/api/admin/events/" + EVENT + "/room").contentType(MediaType.APPLICATION_JSON).content("{\"rate\":5}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void anIdThatIsNotAUuidIs400() throws Exception {
        mvc.perform(delete("/api/admin/events/not-an-id")).andExpect(status().isBadRequest());
    }
}
