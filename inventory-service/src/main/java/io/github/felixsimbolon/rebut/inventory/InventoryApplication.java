package io.github.felixsimbolon.rebut.inventory;

import java.time.Clock;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
@EnableConfigurationProperties(InventoryProperties.class)
public class InventoryApplication {

    public static void main(String[] args) {
        SpringApplication.run(InventoryApplication.class, args);
    }

    // Deadlines use the application clock, not Postgres now(), so tests can move time forward.
    // This assumes every instance's clock is kept in sync (NTP).
    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }
}
