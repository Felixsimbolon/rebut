package io.github.felixsimbolon.rebut.demo.web;

import io.github.felixsimbolon.rebut.demo.buy.PaymentProxy;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Rebut Pay: like paying a virtual account, whoever holds the code can look it up and pay it, logged in or not. */
@RestController
@RequestMapping("/api/pay")
class PayController {

    record Pay(String card) {
    }

    private final PaymentProxy proxy;

    PayController(PaymentProxy proxy) {
        this.proxy = proxy;
    }

    @GetMapping("/{code}")
    ResponseEntity<String> payment(@PathVariable String code, @RequestHeader(value = "X-Visitor-Id", required = false) String visitor,
            HttpServletRequest request) {
        return Forwarded.call(() -> proxy.payment(payer(visitor, request), code));
    }

    @PostMapping("/{code}")
    ResponseEntity<String> pay(@PathVariable String code, @RequestBody Pay body,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestHeader(value = "X-Visitor-Id", required = false) String visitor, HttpServletRequest request) {
        return Forwarded.call(() -> proxy.pay(payer(visitor, request), code, body.card(), key));
    }

    /** Named by the page's tab id when it sends one, else by the caller's address, so the gateway's limit has someone to count. */
    private static String payer(String visitor, HttpServletRequest request) {
        String who = visitor != null && !visitor.isBlank() ? visitor : request.getRemoteAddr();
        String safe = who.replaceAll("[^A-Za-z0-9.:-]", "-");
        return "pay-" + (safe.length() > 64 ? safe.substring(0, 64) : safe);
    }
}
