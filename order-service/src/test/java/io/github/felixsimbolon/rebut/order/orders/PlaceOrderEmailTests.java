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

/** The optional email on POST /orders, against the controller alone, so it needs no Docker. */
class PlaceOrderEmailTests {

    private static final UUID CATEGORY = UUID.fromString("00000000-0000-7000-8000-000000000001");

    private final Orders orders = mock(Orders.class);
    private final StockGate gate = mock(StockGate.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        when(gate.admit(anyString(), anyString(), any(), anyInt())).thenReturn(StockGate.Outcome.DISABLED);
        UUID orderId = UUID.randomUUID();
        when(orders.place(anyString(), anyString(), any(), anyInt(), anyBoolean(), any(), any())).thenReturn(
                new Orders.Placed(new Order(orderId, "you-1", CATEGORY, 2, OrderStatus.PENDING, null, null, null, null, null, null, null,
                        List.of()), true));
        mvc = MockMvcBuilders.standaloneSetup(new OrderController(orders, new OrderProperties(4), gate)).build();
    }

    private ResultActions place(String body) throws Exception {
        return mvc.perform(post("/orders")
                .header("X-Buyer-Id", "you-1")
                .header("Idempotency-Key", "key-1")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private static String body(String emailField) {
        return "{\"categoryId\":\"" + CATEGORY + "\",\"quantity\":2" + emailField + "}";
    }

    @Test
    void anAddressIsPassedOnToTheOrder() throws Exception {
        place(body(",\"email\":\"visitor@example.com\"")).andExpect(status().isAccepted());

        verify(orders).place(eq("you-1"), eq("key-1"), eq(CATEGORY), eq(2), eq(false), eq("visitor@example.com"),
                eq(SeatRequest.NONE));
    }

    @Test
    void noAddressStaysNull() throws Exception {
        place(body("")).andExpect(status().isAccepted());

        verify(orders).place(eq("you-1"), eq("key-1"), eq(CATEGORY), eq(2), eq(false), isNull(), eq(SeatRequest.NONE));
    }

    @Test
    void aNullAddressIsTheSameAsNone() throws Exception {
        place(body(",\"email\":null")).andExpect(status().isAccepted());

        verify(orders).place(eq("you-1"), eq("key-1"), eq(CATEGORY), eq(2), eq(false), isNull(), eq(SeatRequest.NONE));
    }

    @Test
    void anAddressThatDoesNotLookLikeOneIsRefusedBeforeAnyOrderIsWritten() throws Exception {
        for (String bad : new String[] {"", "visitor", "visitor@", "@example.com", "visitor@example", "a b@example.com",
                "a@b@example.com", "visitor@example.com\\r\\nBcc: x@example.com"}) {
            place(body(",\"email\":\"" + bad + "\"")).andExpect(status().isBadRequest());
        }

        verify(orders, never()).place(anyString(), anyString(), any(), anyInt(), anyBoolean(), any(), any());
    }

    @Test
    void anAddressOverTheMailLimitIsRefused() throws Exception {
        String tooLong = "a".repeat(250) + "@b.co";

        place(body(",\"email\":\"" + tooLong + "\"")).andExpect(status().isBadRequest());

        verify(orders, never()).place(anyString(), anyString(), any(), anyInt(), anyBoolean(), any(), any());
    }
}
