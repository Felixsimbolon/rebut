package io.github.felixsimbolon.rebut.fakebank;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties(FakeBankProperties.class)
public class FakeBankApplication {

    public static void main(String[] args) {
        SpringApplication.run(FakeBankApplication.class, args);
    }
}
