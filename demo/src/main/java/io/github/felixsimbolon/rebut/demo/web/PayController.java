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
    ResponseEntity<String> payment(@PathVariable String code, HttpServletRequest request) {
        return Forwarded.call(() -> proxy.payment(request.getRemoteAddr(), code));
    }

    @PostMapping("/{code}")
    ResponseEntity<String> pay(@PathVariable String code, @RequestBody Pay body,
            @RequestHeader(value = "Idempotency-Key", required = false) String key, HttpServletRequest request) {
        return Forwarded.call(() -> proxy.pay(request.getRemoteAddr(), code, body.card(), key));
    }
}
