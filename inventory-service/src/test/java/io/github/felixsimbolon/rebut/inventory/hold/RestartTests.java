package io.github.felixsimbolon.rebut.inventory.hold;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.github.felixsimbolon.rebut.inventory.InventoryApplication;
import io.github.felixsimbolon.rebut.inventory.catalog.CatalogRepository;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Starts and stops the real application twice against one database, with the real clock. */
class RestartTests {

    @Test
    void unpaidHoldsComeBackOnSaleAfterTheServiceRestarts() {
        try (PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:18.7")) {
            postgres.start();

            UUID category;
            try (ConfigurableApplicationContext before = start(postgres, false)) {
                CatalogRepository catalog = before.getBean(CatalogRepository.class);
                category = catalog.createCategory(catalog.createEvent("Concert").id(), "CAT 1", 10).id();
                Holds holds = before.getBean(Holds.class);
                for (int i = 0; i < 5; i++) {
                    holds.hold(UUID.randomUUID(), category, 2);
                }
                assertThat(catalog.category(category).orElseThrow().available()).isZero();
            }

            try (ConfigurableApplicationContext after = start(postgres, true)) {
                CatalogRepository catalog = after.getBean(CatalogRepository.class);
                await().atMost(Duration.ofSeconds(15))
                        .untilAsserted(() -> assertThat(catalog.category(category).orElseThrow().available()).isEqualTo(10));
            }
        }
    }

    private static ConfigurableApplicationContext start(PostgreSQLContainer postgres, boolean sweeperEnabled) {
        return new SpringApplicationBuilder(InventoryApplication.class).run(
                "--spring.datasource.url=" + postgres.getJdbcUrl(),
                "--spring.datasource.username=" + postgres.getUsername(),
                "--spring.datasource.password=" + postgres.getPassword(),
                "--server.port=0",
                "--inventory.hold-duration=1s",
                "--inventory.sweeper.enabled=" + sweeperEnabled,
                "--inventory.sweeper.interval=200ms");
    }
}
