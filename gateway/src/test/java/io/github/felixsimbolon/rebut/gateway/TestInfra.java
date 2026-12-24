package io.github.felixsimbolon.rebut.gateway;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

/** One Redis and one pair of stubs for the whole test run, so Spring can reuse contexts across test classes. */
final class TestInfra {

    static final GenericContainer<?> REDIS =
            new GenericContainer<>(DockerImageName.parse("redis:8.10.3")).withExposedPorts(6379);
    static final StubUpstream ORDER = new StubUpstream("order", false);
    static final StubUpstream INVENTORY = new StubUpstream("inventory", false);
    static final StubUpstream IDENTITY = new StubUpstream("identity", false);

    static {
        REDIS.start();
    }

    private TestInfra() {
    }

    static void register(DynamicPropertyRegistry registry) {
        registry.add("gateway.order-url", ORDER::url);
        registry.add("gateway.inventory-url", INVENTORY::url);
        registry.add("gateway.identity-url", IDENTITY::url);
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
    }
}
