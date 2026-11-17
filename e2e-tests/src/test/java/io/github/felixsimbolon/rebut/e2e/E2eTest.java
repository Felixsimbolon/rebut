package io.github.felixsimbolon.rebut.e2e;

import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.BeforeAll;

abstract class E2eTest {

    @BeforeAll
    static void stackIsUp() {
        Stack.awaitHealthy(Stack.INVENTORY);
        Stack.awaitHealthy(Stack.ORDER);
        Stack.awaitHealthy(Stack.GATEWAY_MANAGEMENT);
    }

    static void summary(String scenario, String details) {
        System.out.println("[e2e] " + scenario + ": " + details);
    }

    static Map<String, Long> sorted(Map<String, Long> counts) {
        return new TreeMap<>(counts);
    }
}
