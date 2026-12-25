package io.github.felixsimbolon.rebut.payment;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Placeholder defaults until the stage 5 load test gives real numbers. */
@ConfigurationProperties("payment")
public record PaymentProperties(
        @DefaultValue Bank bank,
        @DefaultValue ChargeRetry chargeRetry,
        @DefaultValue Retrying recheck,
        @DefaultValue Retrying refund,
        @DefaultValue Retrying payout,
        @DefaultValue SafetyNet safetyNet) {

    public record Bank(
            @DefaultValue("http://localhost:8090") URI url,
            @DefaultValue("2s") Duration callTimeout,
            @DefaultValue Retry retry,
            @DefaultValue CircuitBreaker circuitBreaker) {
    }

    /** Extra tries of one bank call, with the same idempotency key, after a timeout, a connection error or a 5xx. */
    public record Retry(
            @DefaultValue("2") int extraAttempts,
            @DefaultValue("200ms") Duration pause) {
    }

    /** Opens when failureRate percent of the last windowSize calls failed, then rejects calls for openFor. */
    public record CircuitBreaker(
            @DefaultValue("20") int windowSize,
            @DefaultValue("10") int minimumCalls,
            @DefaultValue("50") float failureRate,
            @DefaultValue("10s") Duration openFor) {
    }

    /** How a background job is spaced out: the first retry after firstDelay, the second after secondDelay, every later one after laterDelay. */
    public interface Spacing {

        Duration firstDelay();

        Duration secondDelay();

        Duration laterDelay();
    }

    /** Spacing of a job (re-check of an unknown charge, refund, payout) that keeps going until giveUpAfter. */
    public record Retrying(
            @DefaultValue("1s") Duration firstDelay,
            @DefaultValue("5s") Duration secondDelay,
            @DefaultValue("30s") Duration laterDelay,
            @DefaultValue("1h") Duration giveUpAfter) implements Spacing {
    }

    /**
     * Spacing of the retries of a charge the circuit breaker refused. They stop at the hold deadline instead of
     * after a fixed time. A half-open breaker refuses calls only until its trial calls finish, hence the short first wait.
     */
    public record ChargeRetry(
            @DefaultValue("1s") Duration firstDelay,
            @DefaultValue("5s") Duration secondDelay,
            @DefaultValue("10s") Duration laterDelay) implements Spacing {
    }

    /** Finds payments that a crash left without anyone working on them. */
    public record SafetyNet(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("10s") Duration interval,
            @DefaultValue("30s") Duration chargingStuckAfter,
            @DefaultValue("60s") Duration jobLostAfter,
            @DefaultValue("100") int batchSize) {
    }
}
