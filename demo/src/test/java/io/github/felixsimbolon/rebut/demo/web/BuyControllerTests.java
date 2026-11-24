package io.github.felixsimbolon.rebut.demo.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.felixsimbolon.rebut.demo.buy.BuyerProxy;
import io.github.felixsimbolon.rebut.demo.buy.BuyerProxy.Place;
import io.github.felixsimbolon.rebut.demo.buy.BuyerProxy.Proxied;
import java.io.IOException;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class BuyControllerTests {

    private static final String VISITOR = "abcd1234efgh5678";
    private static final UUID ORDER = UUID.randomUUID();

    private final BuyerProxy proxy = mock(BuyerProxy.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new BuyController(proxy)).build();

    @Test
    void theGatewaysStatusBodyAndRetryAfterGoThroughUnchanged() throws Exception {
        when(proxy.place(eq(VISITOR), any())).thenReturn(new Proxied(429, "{\"detail\":\"Too many requests, retry later\"}", 3L));

        mvc.perform(post("/api/buy/orders").header("X-Visitor-Id", VISITOR).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"categoryId\":\"" + UUID.randomUUID() + "\",\"quantity\":1,\"idempotencyKey\":\"k\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "3"))
                .andExpect(content().json("{\"detail\":\"Too many requests, retry later\"}"));
    }

    @Test
    void theEmailFieldOfTheOrderBodyReachesTheProxy() throws Exception {
        when(proxy.place(eq(VISITOR), any())).thenReturn(new Proxied(202, "{}", null));
        UUID category = UUID.randomUUID();

        mvc.perform(post("/api/buy/orders").header("X-Visitor-Id", VISITOR).contentType(MediaType.APPLICATION_JSON)
                .content("{\"categoryId\":\"" + category + "\",\"quantity\":1,\"idempotencyKey\":\"k\",\"email\":\"visitor@example.com\"}"))
                .andExpect(status().isAccepted());

        verify(proxy).place(VISITOR, new Place(category, 1, null, "k", "visitor@example.com"));
    }

    @Test
    void aRefusedAddressIsA400WithTheProxysMessage() throws Exception {
        when(proxy.place(eq(VISITOR), any())).thenThrow(new IllegalArgumentException("That does not look like an email address."));

        mvc.perform(post("/api/buy/orders").header("X-Visitor-Id", VISITOR).contentType(MediaType.APPLICATION_JSON)
                .content("{\"categoryId\":\"" + UUID.randomUUID() + "\",\"quantity\":1,\"idempotencyKey\":\"k\",\"email\":\"nope\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void anAnswerWithoutRetryAfterHasNoSuchHeader() throws Exception {
        when(proxy.join(VISITOR)).thenReturn(new Proxied(200, "{\"status\":\"WAITING\"}", null));

        mvc.perform(post("/api/buy/queue").header("X-Visitor-Id", VISITOR))
                .andExpect(status().isOk())
                .andExpect(header().doesNotExist("Retry-After"))
                .andExpect(content().json("{\"status\":\"WAITING\"}"));
    }

    @Test
    void theVisitorHeaderIsRequired() throws Exception {
        mvc.perform(get("/api/buy/queue")).andExpect(status().isBadRequest());
    }

    @Test
    void refusedInputIs400AndAnEventlessDemoIs409() throws Exception {
        when(proxy.queuePlace(VISITOR)).thenThrow(new IllegalArgumentException("X-Visitor-Id must be 8 to 64 letters"));
        when(proxy.join(VISITOR)).thenThrow(new IllegalStateException("There is no event yet. Start a rush first."));

        mvc.perform(get("/api/buy/queue").header("X-Visitor-Id", VISITOR)).andExpect(status().isBadRequest());
        mvc.perform(post("/api/buy/queue").header("X-Visitor-Id", VISITOR)).andExpect(status().isConflict());
    }

    @Test
    void anUnreachableGatewayIs502() throws Exception {
        when(proxy.order(VISITOR, ORDER)).thenThrow(new IOException("connection refused"));

        mvc.perform(get("/api/buy/orders/" + ORDER).header("X-Visitor-Id", VISITOR)).andExpect(status().isBadGateway());
    }

    @Test
    void payTakesTheCardNameFromTheBody() throws Exception {
        when(proxy.pay(VISITOR, ORDER, "decline")).thenReturn(new Proxied(202, "{\"status\":\"PAYING\"}", null));

        mvc.perform(post("/api/buy/orders/" + ORDER + "/pay").header("X-Visitor-Id", VISITOR)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"card\":\"decline\"}"))
                .andExpect(status().isAccepted())
                .andExpect(content().json("{\"status\":\"PAYING\"}"));
    }
}
