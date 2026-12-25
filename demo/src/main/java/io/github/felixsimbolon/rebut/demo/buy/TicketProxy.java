package io.github.felixsimbolon.rebut.demo.buy;

import static io.github.felixsimbolon.rebut.demo.buy.BuyerProxy.forward;
import static io.github.felixsimbolon.rebut.demo.buy.BuyerProxy.from;
import static io.github.felixsimbolon.rebut.demo.buy.BuyerProxy.who;

import io.github.felixsimbolon.rebut.demo.DemoProperties;
import io.github.felixsimbolon.rebut.demo.Upstream;
import io.github.felixsimbolon.rebut.demo.Upstream.Reply;
import io.github.felixsimbolon.rebut.demo.buy.BuyerProxy.Proxied;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * My tickets and resale, forwarded to the gateway with the account's token. Order decides who may do what; this only
 * refuses requests that cannot be right.
 */
@Component
public class TicketProxy {

    private static final int MAX_CODE_LENGTH = 64;
    private static final int MAX_KEY_LENGTH = 128;

    private final DemoProperties props;
    private final Upstream http;
    private final JsonMapper json;

    public TicketProxy(DemoProperties props, Upstream http, JsonMapper json) {
        this.props = props;
        this.http = http;
        this.json = json;
    }

    /** Public, like the event it belongs to. */
    public Proxied listings(String address, UUID eventId) throws IOException, InterruptedException {
        return forward(http.get(props.gatewayUrl() + "/events/" + eventId + "/listings", from(address)));
    }

    public Proxied tickets(Buyer buyer) throws IOException, InterruptedException {
        return forward(http.get(props.gatewayUrl() + "/tickets", who(buyer)));
    }

    /** The answer carries the claim code, the only time it can be read. */
    public Proxied startTransfer(Buyer buyer, UUID ticketId) throws IOException, InterruptedException {
        return forward(http.post(ticket(ticketId) + "/transfer", null, who(buyer)));
    }

    public Proxied cancelTransfer(Buyer buyer, UUID ticketId) throws IOException, InterruptedException {
        return forward(http.post(ticket(ticketId) + "/transfer/cancel", null, who(buyer)));
    }

    public Proxied claim(Buyer buyer, String code, String email) throws IOException, InterruptedException {
        if (code == null || code.isBlank() || code.length() > MAX_CODE_LENGTH) {
            throw new IllegalArgumentException("Enter the claim code you were sent.");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", code.strip());
        putEmail(body, email);
        return forward(http.post(props.gatewayUrl() + "/tickets/claim", json.writeValueAsString(body), who(buyer)));
    }

    public Proxied list(Buyer buyer, UUID ticketId, Long price, String email) throws IOException, InterruptedException {
        if (price == null || price < 1) {
            throw new IllegalArgumentException("The price must be a whole number above zero.");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("price", price);
        putEmail(body, email);
        return forward(http.post(ticket(ticketId) + "/listing", json.writeValueAsString(body), who(buyer)));
    }

    public Proxied cancelListing(Buyer buyer, UUID ticketId) throws IOException, InterruptedException {
        return forward(http.post(ticket(ticketId) + "/listing/cancel", null, who(buyer)));
    }

    public Proxied reserve(Buyer buyer, UUID listingId, String idempotencyKey, String email)
            throws IOException, InterruptedException {
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > MAX_KEY_LENGTH) {
            throw new IllegalArgumentException("The idempotency key is required and at most " + MAX_KEY_LENGTH + " characters");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        putEmail(body, email);
        Map<String, String> headers = new LinkedHashMap<>(who(buyer));
        headers.put("Idempotency-Key", idempotencyKey);
        return forward(http.post(props.gatewayUrl() + "/listings/" + listingId + "/reserve",
                json.writeValueAsString(body), headers));
    }

    public Proxied resales(Buyer buyer) throws IOException, InterruptedException {
        return forward(http.get(props.gatewayUrl() + "/resales", who(buyer)));
    }

    /** With this demo's clock, so the page can count down to the reservation's end. */
    public Proxied resale(Buyer buyer, UUID resaleId) throws IOException, InterruptedException {
        Reply reply = http.get(props.gatewayUrl() + "/resales/" + resaleId, who(buyer));
        if (reply.status() != 200) {
            return forward(reply);
        }
        JsonNode view = json.readTree(reply.body());
        if (view instanceof ObjectNode node) {
            node.put("serverTime", System.currentTimeMillis());
            return new Proxied(200, json.writeValueAsString(node), null);
        }
        return forward(reply);
    }

    /** Order takes one payment per purchase, so a second click gets its 409. */
    public Proxied pay(Buyer buyer, UUID resaleId, String card) throws IOException, InterruptedException {
        String token = card == null ? null : BuyerProxy.CARDS.get(card);
        if (token == null) {
            throw new IllegalArgumentException("The card must be one of " + new TreeSet<>(BuyerProxy.CARDS.keySet()));
        }
        return forward(http.post(props.gatewayUrl() + "/resales/" + resaleId + "/pay",
                json.writeValueAsString(Map.of("paymentMethod", token)), who(buyer)));
    }

    private String ticket(UUID ticketId) {
        return props.gatewayUrl() + "/tickets/" + ticketId;
    }

    private static void putEmail(Map<String, Object> body, String given) {
        String email = BuyerProxy.email(given);
        if (email != null) {
            body.put("email", email);
        }
    }
}
