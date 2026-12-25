package io.github.felixsimbolon.rebut.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.annotation.DirtiesContext;

/**
 * The whole application context with nothing to connect to: every bean finds what it needs, or this fails. Needs no
 * Docker, unlike the other context tests. Ports are closed ones, and the sweeper and listeners are not started.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:postgresql://localhost:1/inventory_db",
        "spring.flyway.enabled=false",
        "spring.kafka.bootstrap-servers=localhost:1",
        "spring.kafka.admin.auto-create=false",
        "spring.kafka.listener.auto-startup=false",
        "spring.data.redis.port=1",
        "inventory.sweeper.enabled=false"
})
@DirtiesContext
class InventoryWiringTests {

    @Autowired
    ApplicationContext context;

    @Test
    void theContextStarts() {
        assertThat(context.getId()).isNotBlank();
    }
}
