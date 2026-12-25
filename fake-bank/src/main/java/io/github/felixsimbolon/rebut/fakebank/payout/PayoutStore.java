package io.github.felixsimbolon.rebut.fakebank.payout;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

@Component
public class PayoutStore {

    record Placement(Payout payout, boolean created) {
    }

    private final ConcurrentHashMap<String, Payout> payouts = new ConcurrentHashMap<>();

    /** Requests with the same key race here, and exactly one of them creates the record and pays. */
    Placement pay(String key, long amount, String payee) {
        boolean[] created = {false};
        Payout payout = payouts.computeIfAbsent(key, k -> {
            created[0] = true;
            return new Payout(k, amount, payee);
        });
        return new Placement(payout, created[0]);
    }

    Optional<Payout> find(String key) {
        return Optional.ofNullable(payouts.get(key));
    }

    public List<Payout> all() {
        return List.copyOf(payouts.values());
    }

    public void clear() {
        payouts.clear();
    }
}
