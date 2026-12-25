package io.github.felixsimbolon.rebut.fakebank;

import io.github.felixsimbolon.rebut.fakebank.admin.BankMode;
import io.github.felixsimbolon.rebut.fakebank.admin.ModeState;
import io.github.felixsimbolon.rebut.fakebank.charge.ChargeStore;
import io.github.felixsimbolon.rebut.fakebank.payout.PayoutStore;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** The delays are short so the slow and no-reply tokens can be tested in real time. */
@SpringBootTest(properties = {"fake-bank.slow-delay=500ms", "fake-bank.no-reply-hold=300ms"})
@AutoConfigureMockMvc
public abstract class BankTestBase {

    @Autowired
    protected MockMvcTester mvc;

    @Autowired
    protected ChargeStore store;

    @Autowired
    ModeState mode;

    @Autowired
    PayoutStore payouts;

    @BeforeEach
    void resetBank() {
        store.clear();
        payouts.clear();
        mode.set(BankMode.NORMAL);
    }

    protected MvcTestResult charge(String key, long amount, String paymentMethod) {
        String body = """
                {"idempotencyKey": "%s", "amount": %d, "paymentMethod": "%s"}
                """.formatted(key, amount, paymentMethod);
        return mvc.post().uri("/charges").contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }

    protected MvcTestResult get(String key) {
        return mvc.get().uri("/charges/{key}", key).exchange();
    }

    protected MvcTestResult refund(String key) {
        return mvc.post().uri("/charges/{key}/refund", key).exchange();
    }
}
