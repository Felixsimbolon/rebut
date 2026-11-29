package io.github.felixsimbolon.rebut.demo.web;

import io.github.felixsimbolon.rebut.demo.buy.BuyerProxy;
import io.github.felixsimbolon.rebut.demo.buy.BuyerProxy.Place;
import io.github.felixsimbolon.rebut.demo.buy.BuyerProxy.Proxied;
import java.io.IOException;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** The Buy it yourself panel's endpoints. Each browser tab sends its own id in X-Visitor-Id. */
@RestController
@RequestMapping("/api/buy")
class BuyController {

    record Pay(String card) {
    }

    private static final String VISITOR = "X-Visitor-Id";

    private final BuyerProxy proxy;

    BuyController(BuyerProxy proxy) {
        this.proxy = proxy;
    }

    @PostMapping("/queue")
    ResponseEntity<String> join(@RequestHeader(VISITOR) String visitor) {
        return call(() -> proxy.join(visitor));
    }

    @GetMapping("/queue")
    ResponseEntity<String> queuePlace(@RequestHeader(VISITOR) String visitor) {
        return call(() -> proxy.queuePlace(visitor));
    }

    @PostMapping("/orders")
    ResponseEntity<String> place(@RequestHeader(VISITOR) String visitor, @RequestBody Place place) {
        return call(() -> proxy.place(visitor, place));
    }

    @GetMapping("/orders/{orderId}")
    ResponseEntity<String> order(@RequestHeader(VISITOR) String visitor, @PathVariable UUID orderId) {
        return call(() -> proxy.order(visitor, orderId));
    }

    @PostMapping("/orders/{orderId}/pay")
    ResponseEntity<String> pay(@RequestHeader(VISITOR) String visitor, @PathVariable UUID orderId, @RequestBody Pay pay) {
        return call(() -> proxy.pay(visitor, orderId, pay.card()));
    }

    private interface Call {

        Proxied run() throws IOException, InterruptedException;
    }

    /** The gateway's own answer goes through unchanged, so the page can show a 429 with its Retry-After. */
    private static ResponseEntity<String> call(Call call) {
        try {
            Proxied reply = call.run();
            ResponseEntity.BodyBuilder response = ResponseEntity.status(reply.status()).contentType(MediaType.APPLICATION_JSON);
            if (reply.retryAfter() != null) {
                response.header(HttpHeaders.RETRY_AFTER, Long.toString(reply.retryAfter()));
            }
            return response.body(reply.body());
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        } catch (IllegalStateException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, e.getMessage());
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "The gateway did not answer: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Interrupted");
        }
    }
}
