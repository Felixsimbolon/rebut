package io.github.felixsimbolon.rebut.order.orders;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.felixsimbolon.rebut.order.OrderProperties;
import io.github.felixsimbolon.rebut.order.stock.StockGate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** The seat fields of POST /orders, against the controller alone, so it needs no Docker. */
class SeatRequestTests {

    private static final UUID CATEGORY = UUID.fromString("00000000-0000-7000-8000-000000000001");
    private static final UUID A1 = UUID.fromString("00000000-0000-7000-8000-0000000000a1");
    private static final UUID A2 = UUID.fromString("00000000-0000-7000-8000-0000000000a2");

    private final Orders orders = mock(Orders.class);
    private final StockGate gate = mock(StockGate.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        when(gate.admit(anyString(), anyString(), any(), anyInt())).thenReturn(StockGate.Outcome.DISABLED);
        when(orders.place(anyString(), anyString(), any(), anyInt(), anyBoolean(), any(), any())).thenReturn(
                new Orders.Placed(new Order(UUID.randomUUID(), "you-1", CATEGORY, 2, OrderStatus.PENDING, null, null,
                        null, null, null, null, null, List.of()), true));
        mvc = MockMvcBuilders.standaloneSetup(new OrderController(orders, new OrderProperties(4), gate)).build();
    }

    private ResultActions place(String fields) throws Exception {
        return mvc.perform(post("/orders")
                .header("X-Buyer-Id", "you-1")
                .header("Idempotency-Key", "key-1")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"categoryId\":\"" + CATEGORY + "\"" + fields + "}"));
    }

    private static String ids(UUID... ids) {
        return "[\"" + String.join("\",\"", List.of(ids).stream().map(UUID::toString).toList()) + "\"]";
    }

    @Test
    void namedSeatsGiveTheQuantityAndSkipTheStockGate() throws Exception {
        place(",\"seatIds\":" + ids(A1, A2)).andExpect(status().isAccepted());

        verify(orders).place(eq("you-1"), eq("key-1"), eq(CATEGORY), eq(2), eq(false), isNull(),
                eq(new SeatRequest(List.of(A1, A2), null)));
        verify(gate, never()).admit(anyString(), anyString(), any(), anyInt());
    }

    @Test
    void aBestAvailableRequestSkipsTheStockGate() throws Exception {
        place(",\"quantity\":3,\"bestAvailable\":true,\"together\":false").andExpect(status().isAccepted());

        verify(orders).place(eq("you-1"), eq("key-1"), eq(CATEGORY), eq(3), eq(false), isNull(),
                eq(new SeatRequest(List.of(), false)));
        verify(gate, never()).admit(anyString(), anyString(), any(), anyInt());
    }

    @Test
    void aPlainQuantityStillAsksTheStockGate() throws Exception {
        place(",\"quantity\":2").andExpect(status().isAccepted());

        verify(gate).admit("you-1", "key-1", CATEGORY, 2);
    }

    @Test
    void seatListsThatDoNotAddUpAreRefused() throws Exception {
        place(",\"seatIds\":" + ids(A1, A1)).andExpect(status().isBadRequest());
        place(",\"quantity\":3,\"seatIds\":" + ids(A1, A2)).andExpect(status().isBadRequest());
        place(",\"seatIds\":" + ids(A1, A2, CATEGORY, UUID.randomUUID(), UUID.randomUUID()))
                .andExpect(status().isBadRequest());
        place(",\"seatIds\":" + ids(A1) + ",\"bestAvailable\":true").andExpect(status().isBadRequest());
        place(",\"seatIds\":[null]").andExpect(status().isBadRequest());

        verify(orders, never()).place(anyString(), anyString(), any(), anyInt(), anyBoolean(), any(), any());
    }
}
