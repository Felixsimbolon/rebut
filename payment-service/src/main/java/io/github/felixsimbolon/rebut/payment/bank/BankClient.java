package io.github.felixsimbolon.rebut.payment.bank;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.retry.Retry;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Duration;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * The only door to the bank. The order id, or the resale purchase id, is the idempotency key of every call, so
 * repeating a call is always safe. Retries and the circuit breaker are applied to each call here; the callers only see
 * what the bank said, or that it said nothing usable.
 */
public class BankClient {

    private static final Logger log = LoggerFactory.getLogger(BankClient.class);

    public enum ChargeResult {
        CHARGED,
        DECLINED,
        /** Timeout, error, or an answer that is not final. Money may or may not have moved. */
        UNKNOWN,
        /** The circuit breaker refused the call, so nothing was sent. */
        CIRCUIT_OPEN
    }

    public enum LookupResult {
        CHARGED,
        DECLINED,
        PROCESSING,
        /** The bank has no record of the charge, so it never arrived. */
        NEVER_RECEIVED,
        /** Timeout, error, circuit open, or a status that makes no sense for a charge in doubt. */
        NO_ANSWER
    }

    public enum RefundResult {
        REFUNDED,
        FAILED
    }

    public enum PayoutResult {
        PAID,
        FAILED
    }

    public enum PayoutLookup {
        PAID,
        /** The bank has no payout under this key, so sending it cannot pay twice. */
        NOT_FOUND,
        NO_ANSWER
    }

    /** A call that timed out, could not connect, or got a 5xx. Counts against the circuit breaker and is retried. */
    static final class BankCallFailed extends RuntimeException {

        BankCallFailed(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private record Reply(int status, String body) {
    }

    private record ChargeRequest(String idempotencyKey, long amount, String paymentMethod) {
    }

    private record PayoutRequest(String idempotencyKey, long amount, String payee) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record StoredCharge(String status) {
    }

    private final HttpClient http;
    private final URI baseUrl;
    private final Duration callTimeout;
    private final CircuitBreaker circuitBreaker;
    private final Retry retry;
    private final JsonMapper json;
    private final MeterRegistry metrics;
    private final Tracer tracer;
    private final Propagator propagator;

    BankClient(HttpClient http, URI baseUrl, Duration callTimeout, CircuitBreaker circuitBreaker, Retry retry,
            JsonMapper json, MeterRegistry metrics, Tracer tracer, Propagator propagator) {
        this.http = http;
        this.baseUrl = baseUrl;
        this.callTimeout = callTimeout;
        this.circuitBreaker = circuitBreaker;
        this.retry = retry;
        this.json = json;
        this.metrics = metrics;
        this.tracer = tracer;
        this.propagator = propagator;
    }

    public ChargeResult charge(UUID orderId, long amount, String paymentMethod) {
        return timed("charge", () -> chargeOnce(orderId, amount, paymentMethod));
    }

    public LookupResult lookup(UUID orderId) {
        return timed("lookup", () -> lookupOnce(orderId));
    }

    public RefundResult refund(UUID orderId) {
        return timed("refund", () -> refundOnce(orderId));
    }

    public PayoutResult payout(UUID purchaseId, long amount, String payee) {
        return timed("payout", () -> payoutOnce(purchaseId, amount, payee));
    }

    public PayoutLookup lookupPayout(UUID purchaseId) {
        return timed("payout_lookup", () -> lookupPayoutOnce(purchaseId));
    }

    private PayoutResult payoutOnce(UUID purchaseId, long amount, String payee) {
        try {
            String body = json.writeValueAsString(new PayoutRequest(purchaseId.toString(), amount, payee));
            Reply reply = call(new AtomicBoolean(), "payout", request("/payouts").header("Content-Type", "application/json")
                    .POST(BodyPublishers.ofString(body)).build());
            if ((reply.status() == 201 || reply.status() == 200) && "PAID".equals(statusOf(reply))) {
                return PayoutResult.PAID;
            }
            log.warn("The bank did not pay out resale {}: answer {}", purchaseId, reply.status());
            return PayoutResult.FAILED;
        } catch (CallNotPermittedException | BankCallFailed e) {
            return PayoutResult.FAILED;
        }
    }

    private PayoutLookup lookupPayoutOnce(UUID purchaseId) {
        try {
            Reply reply = call(new AtomicBoolean(), "payout lookup", request("/payouts/" + purchaseId).GET().build());
            if (reply.status() == 404) {
                return PayoutLookup.NOT_FOUND;
            }
            return reply.status() == 200 && "PAID".equals(statusOf(reply)) ? PayoutLookup.PAID : PayoutLookup.NO_ANSWER;
        } catch (CallNotPermittedException | BankCallFailed e) {
            return PayoutLookup.NO_ANSWER;
        }
    }

    private ChargeResult chargeOnce(UUID orderId, long amount, String paymentMethod) {
        AtomicBoolean sent = new AtomicBoolean();
        try {
            String body = json.writeValueAsString(new ChargeRequest(orderId.toString(), amount, paymentMethod));
            Reply reply = call(sent, "charge", request("/charges").header("Content-Type", "application/json")
                    .POST(BodyPublishers.ofString(body)).build());
            return switch (reply.status()) {
                case 201 -> ChargeResult.CHARGED;
                case 402 -> ChargeResult.DECLINED;
                // A repeated charge is answered with the stored record, which can still be PROCESSING.
                case 200 -> switch (statusOf(reply)) {
                    case "CHARGED" -> ChargeResult.CHARGED;
                    case "DECLINED" -> ChargeResult.DECLINED;
                    default -> ChargeResult.UNKNOWN;
                };
                default -> {
                    log.warn("Unexpected bank answer {} to the charge of order {}", reply.status(), orderId);
                    yield ChargeResult.UNKNOWN;
                }
            };
        } catch (CallNotPermittedException e) {
            // The breaker can open between two attempts of one charge; then an earlier attempt did reach the bank.
            return sent.get() ? ChargeResult.UNKNOWN : ChargeResult.CIRCUIT_OPEN;
        } catch (BankCallFailed e) {
            log.warn("Charge of order {} got no usable answer: {}", orderId, e.getMessage());
            return ChargeResult.UNKNOWN;
        }
    }

    private LookupResult lookupOnce(UUID orderId) {
        try {
            Reply reply = call(new AtomicBoolean(), "lookup", request("/charges/" + orderId).GET().build());
            return switch (reply.status()) {
                case 404 -> LookupResult.NEVER_RECEIVED;
                case 200 -> switch (statusOf(reply)) {
                    case "CHARGED" -> LookupResult.CHARGED;
                    case "DECLINED" -> LookupResult.DECLINED;
                    case "PROCESSING" -> LookupResult.PROCESSING;
                    default -> LookupResult.NO_ANSWER;
                };
                default -> LookupResult.NO_ANSWER;
            };
        } catch (CallNotPermittedException | BankCallFailed e) {
            return LookupResult.NO_ANSWER;
        }
    }

    private RefundResult refundOnce(UUID orderId) {
        try {
            Reply reply = call(new AtomicBoolean(), "refund", request("/charges/" + orderId + "/refund").POST(BodyPublishers.noBody()).build());
            if (reply.status() == 200 && "REFUNDED".equals(statusOf(reply))) {
                return RefundResult.REFUNDED;
            }
            log.warn("The bank did not refund order {}: answer {}", orderId, reply.status());
            return RefundResult.FAILED;
        } catch (CallNotPermittedException | BankCallFailed e) {
            return RefundResult.FAILED;
        }
    }

    /** Times the whole operation, retries included, because that is what the caller waits for. */
    private <R extends Enum<R>> R timed(String operation, Supplier<R> action) {
        Timer.Sample sample = Timer.start(metrics);
        R result = action.get();
        sample.stop(Timer.builder("payment.bank.call")
                .description("Time of a bank operation including its retries, by what it returned")
                .tag("operation", operation)
                .tag("result", result.name().toLowerCase(Locale.ROOT))
                .publishPercentileHistogram()
                .register(metrics));
        return result;
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(baseUrl.resolve(path)).timeout(callTimeout);
    }

    /** Retry on the outside, so every attempt goes through the circuit breaker and is counted by it. */
    private Reply call(AtomicBoolean sent, String operation, HttpRequest request) {
        Supplier<Reply> guarded = CircuitBreaker.decorateSupplier(circuitBreaker, () -> {
            sent.set(true);
            return send(operation, request);
        });
        return Retry.decorateSupplier(retry, guarded).get();
    }

    /** One span per attempt, so a retried charge shows each try; the span's id goes to the bank as the traceparent. */
    private Reply send(String operation, HttpRequest request) {
        Span span = tracer.spanBuilder().name("bank " + operation).kind(Span.Kind.CLIENT).remoteServiceName("bank").start();
        try (Tracer.SpanInScope ignored = tracer.withSpan(span)) {
            HttpRequest.Builder traced = HttpRequest.newBuilder(request, (name, value) -> true);
            propagator.inject(span.context(), traced, HttpRequest.Builder::header);
            HttpResponse<String> response = http.send(traced.build(), BodyHandlers.ofString());
            span.tag("http.response.status_code", Integer.toString(response.statusCode()));
            if (response.statusCode() >= 500) {
                throw new BankCallFailed("the bank answered " + response.statusCode(), null);
            }
            return new Reply(response.statusCode(), response.body());
        } catch (IOException e) {
            span.error(e);
            throw new BankCallFailed(e.getClass().getSimpleName() + ": " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            span.error(e);
            throw new BankCallFailed("interrupted", e);
        } catch (BankCallFailed e) {
            span.error(e);
            throw e;
        } finally {
            span.end();
        }
    }

    private String statusOf(Reply reply) {
        try {
            StoredCharge stored = json.readValue(reply.body(), StoredCharge.class);
            return stored.status() == null ? "" : stored.status();
        } catch (JacksonException e) {
            return "";
        }
    }
}
