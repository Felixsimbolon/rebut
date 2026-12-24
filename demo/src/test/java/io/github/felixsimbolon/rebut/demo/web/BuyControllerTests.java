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

import io.github.felixsimbolon.rebut.demo.buy.Buyer;
import io.github.felixsimbolon.rebut.demo.buy.BuyerProxy;
import io.github.felixsimbolon.rebut.demo.buy.BuyerProxy.Place;
import io.github.felixsimbolon.rebut.demo.buy.BuyerProxy.Proxied;
import io.github.felixsimbolon.rebut.demo.identity.AccessToken;
import io.github.felixsimbolon.rebut.demo.identity.SimTokens;
import java.io.IOException;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class BuyControllerTests {

    private static final String VISITOR = "abcd1234efgh5678";
    private static final AccessToken TOKEN = () -> "token-1";
    private static final Buyer BUYER = new Buyer("you-" + VISITOR, TOKEN);
    /** MockMvc's remote address. */
    private static final String ADDRESS = "127.0.0.1";
    private static final UUID ORDER = UUID.randomUUID();

    private final BuyerProxy proxy = mock(BuyerProxy.class);
    private final SimTokens tokens = mock(SimTokens.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new BuyController(proxy, tokens)).build();

    @BeforeEach
    void tokensForTheTab() {
        when(tokens.of(BUYER.id())).thenReturn(TOKEN);
    }

    @Test
    void theGatewaysStatusBodyAndRetryAfterGoThroughUnchanged() throws Exception {
        when(proxy.place(eq(BUYER), any())).thenReturn(new Proxied(429, "{\"detail\":\"Too many requests, retry later\"}", 3L));

        mvc.perform(post("/api/buy/orders").header("X-Visitor-Id", VISITOR).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"categoryId\":\"" + UUID.randomUUID() + "\",\"quantity\":1,\"idempotencyKey\":\"k\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "3"))
                .andExpect(content().json("{\"detail\":\"Too many requests, retry later\"}"));
    }

    @Test
    void theEmailFieldOfTheOrderBodyReachesTheProxy() throws Exception {
        when(proxy.place(eq(BUYER), any())).thenReturn(new Proxied(202, "{}", null));
        UUID category = UUID.randomUUID();

        mvc.perform(post("/api/buy/orders").header("X-Visitor-Id", VISITOR).contentType(MediaType.APPLICATION_JSON)
                .content("{\"categoryId\":\"" + category + "\",\"quantity\":1,\"idempotencyKey\":\"k\",\"email\":\"visitor@example.com\"}"))
                .andExpect(status().isAccepted());

        verify(proxy).place(BUYER, new Place(category, 1, null, "k", "visitor@example.com"));
    }

    @Test
    void aRefusedAddressIsA400WithTheProxysMessage() throws Exception {
        when(proxy.place(eq(BUYER), any())).thenThrow(new IllegalArgumentException("That does not look like an email address."));

        mvc.perform(post("/api/buy/orders").header("X-Visitor-Id", VISITOR).contentType(MediaType.APPLICATION_JSON)
                .content("{\"categoryId\":\"" + UUID.randomUUID() + "\",\"quantity\":1,\"idempotencyKey\":\"k\",\"email\":\"nope\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void oneEventIsReadWithTheVisitorAndKeepsItsStatus() throws Exception {
        UUID event = UUID.randomUUID();
        when(proxy.event(ADDRESS, event)).thenReturn(new Proxied(200, "{\"venue\":\"Hall\"}", null));
        UUID unknown = UUID.randomUUID();
        when(proxy.event(ADDRESS, unknown)).thenReturn(new Proxied(404, "{\"status\":404}", null));

        mvc.perform(get("/api/buy/events/" + event).header("X-Visitor-Id", VISITOR))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"venue\":\"Hall\"}"));
        mvc.perform(get("/api/buy/events/" + unknown).header("X-Visitor-Id", VISITOR))
                .andExpect(status().isNotFound());
    }

    @Test
    void anAnswerWithoutRetryAfterHasNoSuchHeader() throws Exception {
        when(proxy.join(BUYER)).thenReturn(new Proxied(200, "{\"status\":\"WAITING\"}", null));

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
        when(proxy.queuePlace(BUYER)).thenThrow(new IllegalArgumentException("X-Visitor-Id must be 8 to 64 letters"));
        when(proxy.join(BUYER)).thenThrow(new IllegalStateException("There is no event yet. Start a rush first."));

        mvc.perform(get("/api/buy/queue").header("X-Visitor-Id", VISITOR)).andExpect(status().isBadRequest());
        mvc.perform(post("/api/buy/queue").header("X-Visitor-Id", VISITOR)).andExpect(status().isConflict());
    }

    @Test
    void anUnreachableGatewayIs502() throws Exception {
        when(proxy.order(BUYER, ORDER)).thenThrow(new IOException("connection refused"));

        mvc.perform(get("/api/buy/orders/" + ORDER).header("X-Visitor-Id", VISITOR)).andExpect(status().isBadGateway());
    }

    @Test
    void payTakesTheCardNameFromTheBody() throws Exception {
        when(proxy.pay(BUYER, ORDER, "decline")).thenReturn(new Proxied(202, "{\"status\":\"PAYING\"}", null));

        mvc.perform(post("/api/buy/orders/" + ORDER + "/pay").header("X-Visitor-Id", VISITOR)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"card\":\"decline\"}"))
                .andExpect(status().isAccepted())
                .andExpect(content().json("{\"status\":\"PAYING\"}"));
    }

    @Test
    void theStoresCallsReachTheProxyWithTheEventId() throws Exception {
        UUID event = UUID.randomUUID();
        UUID category = UUID.randomUUID();
        when(proxy.events(ADDRESS)).thenReturn(new Proxied(200, "[]", null));
        when(proxy.categories(ADDRESS, event)).thenReturn(new Proxied(200, "[]", null));
        when(proxy.join(BUYER, event)).thenReturn(new Proxied(200, "{\"status\":\"CLOSED\"}", null));
        when(proxy.queuePlace(BUYER, event)).thenReturn(new Proxied(200, "{\"status\":\"WAITING\"}", null));
        when(proxy.place(BUYER, event, new Place(category, 2, "t", "k", null))).thenReturn(new Proxied(202, "{}", null));
        when(proxy.orders(BUYER)).thenReturn(new Proxied(200, "[]", null));

        mvc.perform(get("/api/buy/events").header("X-Visitor-Id", VISITOR)).andExpect(status().isOk());
        mvc.perform(get("/api/buy/events/" + event + "/categories").header("X-Visitor-Id", VISITOR)).andExpect(status().isOk());
        mvc.perform(post("/api/buy/events/" + event + "/queue").header("X-Visitor-Id", VISITOR))
                .andExpect(status().isOk()).andExpect(content().json("{\"status\":\"CLOSED\"}"));
        mvc.perform(get("/api/buy/events/" + event + "/queue").header("X-Visitor-Id", VISITOR))
                .andExpect(content().json("{\"status\":\"WAITING\"}"));
        mvc.perform(post("/api/buy/events/" + event + "/orders").header("X-Visitor-Id", VISITOR).contentType(MediaType.APPLICATION_JSON)
                .content("{\"categoryId\":\"" + category + "\",\"quantity\":2,\"admissionToken\":\"t\",\"idempotencyKey\":\"k\"}"))
                .andExpect(status().isAccepted());
        mvc.perform(get("/api/buy/orders").header("X-Visitor-Id", VISITOR)).andExpect(status().isOk());
    }

    @Test
    void aCancelRefusedWith409KeepsItsMessageAndAnotherBuyersOrderIs404() throws Exception {
        UUID other = UUID.randomUUID();
        when(proxy.cancel(BUYER, ORDER)).thenReturn(new Proxied(409, "{\"message\":\"Only a held order can be cancelled\"}", null));
        when(proxy.cancel(BUYER, other)).thenReturn(new Proxied(404, "{}", null));

        mvc.perform(post("/api/buy/orders/" + ORDER + "/cancel").header("X-Visitor-Id", VISITOR))
                .andExpect(status().isConflict())
                .andExpect(content().json("{\"message\":\"Only a held order can be cancelled\"}"));
        mvc.perform(post("/api/buy/orders/" + other + "/cancel").header("X-Visitor-Id", VISITOR)).andExpect(status().isNotFound());
    }
}
