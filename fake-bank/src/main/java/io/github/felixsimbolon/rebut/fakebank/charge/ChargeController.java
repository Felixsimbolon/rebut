package io.github.felixsimbolon.rebut.fakebank.charge;

import io.github.felixsimbolon.rebut.fakebank.FakeBankProperties;
import io.github.felixsimbolon.rebut.fakebank.charge.ChargeStore.Placement;
import java.time.Duration;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
class ChargeController {

    record ChargeRequest(String idempotencyKey, long amount, String paymentMethod) {
    }

    private final ChargeStore store;
    private final FakeBankProperties properties;

    ChargeController(ChargeStore store, FakeBankProperties properties) {
        this.store = store;
        this.properties = properties;
    }

    @PostMapping("/charges")
    ResponseEntity<ChargeResponse> create(@RequestBody ChargeRequest request) {
        if (request.idempotencyKey() == null || request.idempotencyKey().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "idempotencyKey is required");
        }
        if (request.amount() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "amount must be positive");
        }
        PaymentMethod method = PaymentMethod.fromToken(request.paymentMethod())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Unknown payment method '" + request.paymentMethod() + "'"));

        Placement placement = store.place(request.idempotencyKey(), request.amount(), method, request.paymentMethod());
        Charge charge = placement.charge();
        if (!placement.created()) {
            return replay(charge, request.amount());
        }
        return switch (method) {
            case OK -> body(HttpStatus.CREATED, charge);
            case DECLINE -> body(HttpStatus.PAYMENT_REQUIRED, charge);
            case SLOW -> {
                pause(properties.slowDelay());
                yield body(HttpStatus.CREATED, store.complete(charge));
            }
            case NO_REPLY -> {
                pause(properties.noReplyHold());
                throw new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT, "No reply from the bank");
            }
        };
    }

    @GetMapping("/charges/{key}")
    ChargeResponse get(@PathVariable String key) {
        return store.find(key).map(ChargeResponse::from).orElseThrow(() -> notFound(key));
    }

    @PostMapping("/charges/{key}/refund")
    ChargeResponse refund(@PathVariable String key) {
        Charge charge = store.refund(key).orElseThrow(() -> notFound(key));
        if (charge.status() != ChargeStatus.REFUNDED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Charge " + key + " is " + charge.status() + " and cannot be refunded");
        }
        return ChargeResponse.from(charge);
    }

    private ResponseEntity<ChargeResponse> replay(Charge stored, long amount) {
        if (stored.amount() != amount) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Charge " + stored.idempotencyKey() + " already exists with another amount");
        }
        HttpStatus status = stored.status() == ChargeStatus.DECLINED ? HttpStatus.PAYMENT_REQUIRED : HttpStatus.OK;
        return body(status, stored);
    }

    private static ResponseEntity<ChargeResponse> body(HttpStatus status, Charge charge) {
        return ResponseEntity.status(status).body(ChargeResponse.from(charge));
    }

    private static ResponseStatusException notFound(String key) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Charge " + key + " not found");
    }

    private static void pause(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Interrupted while waiting");
        }
    }
}
