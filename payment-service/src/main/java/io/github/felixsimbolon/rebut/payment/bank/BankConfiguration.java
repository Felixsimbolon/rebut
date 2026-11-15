package io.github.felixsimbolon.rebut.payment.bank;

import io.github.felixsimbolon.rebut.payment.PaymentProperties;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig.SlidingWindowType;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import java.net.http.HttpClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

@Configuration(proxyBeanMethods = false)
class BankConfiguration {

    private static final Logger log = LoggerFactory.getLogger(BankConfiguration.class);

    /** Only calls that failed in transit count. A decline or a 404 is an answer, and the bank is fine. */
    @Bean
    CircuitBreaker bankCircuitBreaker(PaymentProperties properties) {
        PaymentProperties.CircuitBreaker settings = properties.bank().circuitBreaker();
        CircuitBreaker breaker = CircuitBreaker.of("bank", CircuitBreakerConfig.custom()
                .slidingWindowType(SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(settings.windowSize())
                .minimumNumberOfCalls(settings.minimumCalls())
                .failureRateThreshold(settings.failureRate())
                .waitDurationInOpenState(settings.openFor())
                .recordExceptions(BankClient.BankCallFailed.class)
                .build());
        breaker.getEventPublisher().onStateTransition(event -> log.warn("Bank circuit breaker: {}", event.getStateTransition()));
        return breaker;
    }

    @Bean
    Retry bankRetry(PaymentProperties properties) {
        PaymentProperties.Retry settings = properties.bank().retry();
        return Retry.of("bank", RetryConfig.custom()
                .maxAttempts(1 + settings.extraAttempts())
                .waitDuration(settings.pause())
                // A refused call is not retried: the circuit breaker said no on purpose.
                .retryExceptions(BankClient.BankCallFailed.class)
                .build());
    }

    @Bean
    BankClient bankClient(PaymentProperties properties, CircuitBreaker bankCircuitBreaker, Retry bankRetry, JsonMapper json) {
        PaymentProperties.Bank bank = properties.bank();
        HttpClient http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(bank.callTimeout())
                .build();
        return new BankClient(http, bank.url(), bank.callTimeout(), bankCircuitBreaker, bankRetry, json);
    }
}
