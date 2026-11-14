package io.github.felixsimbolon.rebut.fakebank.charge;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

@Component
public class ChargeStore {

    record Placement(Charge charge, boolean created) {
    }

    private final ConcurrentHashMap<String, Charge> charges = new ConcurrentHashMap<>();

    /** Requests with the same key race here, and exactly one of them creates the record. */
    Placement place(String key, long amount, PaymentMethod method, String token) {
        boolean[] created = {false};
        Charge charge = charges.computeIfAbsent(key, k -> {
            created[0] = true;
            return new Charge(k, method.initialStatus(), amount, token);
        });
        return new Placement(charge, created[0]);
    }

    Optional<Charge> find(String key) {
        return Optional.ofNullable(charges.get(key));
    }

    /** Moves a PROCESSING charge to CHARGED. A record cleared meanwhile is not brought back. */
    Charge complete(Charge charge) {
        charges.computeIfPresent(charge.idempotencyKey(),
                (k, current) -> current.status() == ChargeStatus.PROCESSING
                        ? current.withStatus(ChargeStatus.CHARGED) : current);
        return charge.withStatus(ChargeStatus.CHARGED);
    }

    /** Returns the record after the attempt, or empty if the key is unknown. Only CHARGED becomes REFUNDED. */
    Optional<Charge> refund(String key) {
        return Optional.ofNullable(charges.computeIfPresent(key,
                (k, current) -> current.status() == ChargeStatus.CHARGED
                        ? current.withStatus(ChargeStatus.REFUNDED) : current));
    }

    public List<Charge> all() {
        return List.copyOf(charges.values());
    }

    public void clear() {
        charges.clear();
    }
}
