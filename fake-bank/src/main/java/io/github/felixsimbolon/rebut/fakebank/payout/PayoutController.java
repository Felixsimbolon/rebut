package io.github.felixsimbolon.rebut.fakebank.payout;

import io.github.felixsimbolon.rebut.fakebank.payout.PayoutStore.Placement;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Paying money out. The idempotency key makes a repeated request answer with the first payout, never pay again. */
@RestController
class PayoutController {

    record PayoutRequest(String idempotencyKey, long amount, String payee) {
    }

    record PayoutResponse(String idempotencyKey, String status, long amount, String payee) {

        static PayoutResponse of(Payout payout) {
            return new PayoutResponse(payout.idempotencyKey(), "PAID", payout.amount(), payout.payee());
        }
    }

    private final PayoutStore store;

    PayoutController(PayoutStore store) {
        this.store = store;
    }

    @PostMapping("/payouts")
    ResponseEntity<PayoutResponse> create(@RequestBody PayoutRequest request) {
        if (isBlank(request.idempotencyKey()) || isBlank(request.payee()) || request.amount() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "idempotencyKey, payee and a positive amount are required");
        }
        Placement placement = store.pay(request.idempotencyKey(), request.amount(), request.payee());
        Payout payout = placement.payout();
        if (payout.amount() != request.amount() || !payout.payee().equals(request.payee())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Payout " + payout.idempotencyKey() + " already exists with another amount or payee");
        }
        return ResponseEntity.status(placement.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .body(PayoutResponse.of(payout));
    }

    @GetMapping("/payouts/{key}")
    PayoutResponse get(@PathVariable String key) {
        return store.find(key).map(PayoutResponse::of)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Payout " + key + " not found"));
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
