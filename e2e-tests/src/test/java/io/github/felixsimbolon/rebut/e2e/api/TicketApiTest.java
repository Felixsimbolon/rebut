package io.github.felixsimbolon.rebut.e2e.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.nullValue;

import io.github.felixsimbolon.rebut.e2e.TestTokens;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** The ticket, listing and resale routes through the gateway. Each buyer stays within five writes. */
@Tag("system")
class TicketApiTest {

    private static final int PRICE = 150_000;

    private record Owned(String buyer, UUID ticketId, Rest.Category category) {
    }

    /** A buyer with one paid ticket. Two writes of their five are used. */
    private static Owned owner() {
        Rest.Held held = Rest.heldOrder(1);
        Rest.pay(held.buyer(), held.orderId(), "tok_ok").then().statusCode(202);
        Rest.awaitStatus(held.buyer(), held.orderId(), "CONFIRMED");
        String ticket = Rest.gatewayAs(held.buyer()).get("/tickets").then().statusCode(200)
                .body("$", hasSize(1))
                .body("[0].status", equalTo("ACTIVE"))
                .body("[0].faceValue", equalTo(PRICE))
                .body("[0].maxResalePrice", equalTo(PRICE))
                .extract().path("[0].ticketId");
        return new Owned(held.buyer(), UUID.fromString(ticket), held.category());
    }

    private static Response write(String buyer, String path, Object body) {
        var request = Rest.gatewayAs(buyer);
        if (body != null) {
            request.contentType(ContentType.JSON).body(Rest.json(body));
        }
        return request.post(path);
    }

    private static Response list(String buyer, UUID ticket, int price) {
        return write(buyer, "/tickets/" + ticket + "/listing", Map.of("price", price));
    }

    private static Response reserve(String buyer, String listing, String key) {
        var request = Rest.gatewayAs(buyer);
        if (key != null) {
            request.header(Rest.KEY, key);
        }
        return request.post("/listings/{id}/reserve", listing);
    }

    private static Response publicListings(UUID eventId) {
        return Rest.gateway().header("X-Forwarded-For", TestTokens.address("reader-" + UUID.randomUUID()))
                .get("/events/{id}/listings", eventId);
    }

    @Test
    void ticketAndResaleRoutesNeedALogin() {
        Rest.gateway().get("/tickets").then().statusCode(401);
        Rest.gateway().get("/resales").then().statusCode(401);
        Rest.gateway().post("/tickets/{id}/transfer", UUID.randomUUID()).then().statusCode(401);
        Rest.gateway().post("/listings/{id}/reserve", UUID.randomUUID()).then().statusCode(401);
        Rest.gateway().contentType(ContentType.JSON).body("{\"code\":\"x\"}").post("/tickets/claim").then().statusCode(401);
    }

    @Test
    void listingsOfAnEventAreReadWithoutALogin() {
        publicListings(Rest.createCategory(5).eventId()).then().statusCode(200).body("$", hasSize(0));
    }

    @Test
    void aTicketIsListedWithinTheCapAndCannotAlsoBeSent() {
        Owned seller = owner();

        list(seller.buyer(), seller.ticketId(), PRICE + 1).then().statusCode(422);
        list(seller.buyer(), seller.ticketId(), PRICE).then().statusCode(201)
                .body("status", equalTo("LISTED"))
                .body("listing.price", equalTo(PRICE));
        write(seller.buyer(), "/tickets/" + seller.ticketId() + "/transfer", null).then().statusCode(409);

        publicListings(seller.category().eventId()).then().statusCode(200)
                .body("$", hasSize(1))
                .body("[0].price", equalTo(PRICE))
                .body("[0].sellerId", nullValue());
    }

    @Test
    void reservingNeedsAKeyRepeatsWithItAndRefusesTheSellersOwnListing() {
        Owned seller = owner();
        String listing = list(seller.buyer(), seller.ticketId(), PRICE).then().statusCode(201)
                .extract().path("listing.listingId");
        reserve(seller.buyer(), listing, Rest.newKey()).then().statusCode(409);

        String buyer = Rest.newBuyer();
        reserve(buyer, listing, null).then().statusCode(400);
        String key = Rest.newKey();
        String resale = reserve(buyer, listing, key).then().statusCode(201)
                .body("status", equalTo("RESERVED"))
                .body("amount", equalTo(PRICE))
                .extract().path("resaleId");
        reserve(buyer, listing, key).then().statusCode(200).body("resaleId", equalTo(resale));

        Rest.gatewayAs(Rest.newBuyer()).get("/resales/{id}", resale).then().statusCode(404);
        List<String> mine = Rest.gatewayAs(buyer).get("/resales").then().statusCode(200).extract().path("resaleId");
        assertThat(mine).containsExactly(resale);
    }

    @Test
    void onlyTheOwnerSendsATicketAndTheCodeCanBeCancelled() {
        Owned owner = owner();
        String other = Rest.newBuyer();

        write(other, "/tickets/" + owner.ticketId() + "/transfer", null).then().statusCode(404);
        list(other, owner.ticketId(), PRICE).then().statusCode(404);
        write(other, "/tickets/claim", Map.of("code", "NOTA-REAL-CODE-0000")).then().statusCode(404);

        String code = write(owner.buyer(), "/tickets/" + owner.ticketId() + "/transfer", null).then().statusCode(201)
                .body("claimCode", matchesPattern("[A-Z0-9]{4}(-[A-Z0-9]{4}){3}"))
                .extract().path("claimCode");
        write(owner.buyer(), "/tickets/" + owner.ticketId() + "/transfer/cancel", null).then().statusCode(200)
                .body("status", equalTo("ACTIVE"));
        write(other, "/tickets/claim", Map.of("code", code)).then().statusCode(404);
    }
}
