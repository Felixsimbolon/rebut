package io.github.felixsimbolon.rebut.fakebank.admin;

import java.util.concurrent.atomic.AtomicReference;
import org.springframework.stereotype.Component;

@Component
public class ModeState {

    private final AtomicReference<BankMode> mode = new AtomicReference<>(BankMode.NORMAL);

    public BankMode get() {
        return mode.get();
    }

    public void set(BankMode newMode) {
        mode.set(newMode);
    }
}
