package io.github.felixsimbolon.rebut.inventory;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;

/**
 * Every test class using this shares one Spring context and one Postgres container.
 * The category cache TTL is short so tests can watch an entry expire.
 * The scheduled sweeper is off; tests run it by hand after moving the clock.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@SpringBootTest(properties = {"inventory.sweeper.enabled=false", "inventory.category-cache.ttl=2s"})
@AutoConfigureMockMvc
@Import({ContainersTestConfig.class, TestClockConfig.class})
public @interface InventoryTest {
}
