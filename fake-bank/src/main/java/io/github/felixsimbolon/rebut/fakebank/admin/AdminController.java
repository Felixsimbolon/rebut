package io.github.felixsimbolon.rebut.fakebank.admin;

import io.github.felixsimbolon.rebut.fakebank.charge.Charge;
import io.github.felixsimbolon.rebut.fakebank.charge.ChargeStore;
import io.github.felixsimbolon.rebut.fakebank.payout.Payout;
import io.github.felixsimbolon.rebut.fakebank.payout.PayoutStore;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
class AdminController {

    record ModeBody(BankMode mode) {
    }

    private final ModeState mode;
    private final ChargeStore store;
    private final PayoutStore payouts;

    AdminController(ModeState mode, ChargeStore store, PayoutStore payouts) {
        this.mode = mode;
        this.store = store;
        this.payouts = payouts;
    }

    @GetMapping("/admin/mode")
    ModeBody getMode() {
        return new ModeBody(mode.get());
    }

    @PutMapping("/admin/mode")
    ModeBody setMode(@RequestBody ModeBody body) {
        if (body.mode() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "mode is required");
        }
        mode.set(body.mode());
        return body;
    }

    @GetMapping("/admin/charges")
    List<Charge> charges() {
        return store.all();
    }

    @DeleteMapping("/admin/charges")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void clear() {
        store.clear();
    }

    @GetMapping("/admin/payouts")
    List<Payout> payouts() {
        return payouts.all();
    }

    @DeleteMapping("/admin/payouts")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void clearPayouts() {
        payouts.clear();
    }
}
