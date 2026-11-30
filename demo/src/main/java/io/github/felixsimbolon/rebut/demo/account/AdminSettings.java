package io.github.felixsimbolon.rebut.demo.account;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** The admin account created at startup when it does not exist. An empty password means none is created. */
@ConfigurationProperties("rebut.demo.admin")
public record AdminSettings(@DefaultValue("admin") String username, @DefaultValue("") String password) {
}
