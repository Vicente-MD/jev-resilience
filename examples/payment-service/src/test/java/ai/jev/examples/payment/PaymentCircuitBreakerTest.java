// SPDX-License-Identifier: MIT

package ai.jev.examples.payment;

import ai.jev.resilience.exception.SemanticFailureException;
import com.sun.net.httpserver.HttpServer;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.reactor.circuitbreaker.operator.CircuitBreakerOperator;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import reactor.core.publisher.Mono;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Semantic failures open a Resilience4j breaker around the payment service;
 * while it is open, calls are rejected without reaching the downstream, and
 * a healthy half-open probe closes it again.
 * Run: ./mvnw -f examples/payment-service/pom.xml -Dtest=PaymentCircuitBreakerTest test
 */
class PaymentCircuitBreakerTest {
    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private static final String SETTLED = "{\"status\":\"settled\"}";
    private static final String DECLINED = "{\"status\":\"declined\",\"code\":\"LIMIT_EXCEEDED\"}";
    private static final String MAINTENANCE =
            "{\"status\":\"error\",\"message\":\"Payment system under maintenance\"}";
    /** Synthetic fallback: the status is not known, which is not the same as settled. */
    private static final String UNKNOWN = "{\"status\":\"unknown\"}";

    @Test
    void breakerOpensOnSemanticFailuresAndRecovers() throws IOException {
        AtomicInteger downstreamCalls = new AtomicInteger();
        HttpServer stub = startStub(downstreamCalls);

        try (var context = startApplication(stub)) {
            var payments = context.getBean(PaymentService.class);
            CircuitBreaker breaker = newBreaker();

            assertEquals(CircuitBreaker.State.CLOSED, breaker.getState());

            // A legitimate decline passes through and is not a failure.
            assertEquals(DECLINED, fetchStatus(payments, breaker, "declined"));
            assertEquals(0, breaker.getMetrics().getNumberOfFailedCalls());
            assertEquals(CircuitBreaker.State.CLOSED, breaker.getState());

            for (int call = 0; call < 2; call++) {
                assertThrows(SemanticFailureException.class,
                        () -> fetchStatus(payments, breaker, "maintenance"));
            }
            assertEquals(CircuitBreaker.State.OPEN, breaker.getState());
            assertEquals(3, downstreamCalls.get());

            // Rejected while open: the downstream is not called again.
            assertThrows(CallNotPermittedException.class,
                    () -> fetchStatus(payments, breaker, "settled"));
            assertEquals(3, downstreamCalls.get());

            // One healthy probe in half-open closes it again.
            breaker.transitionToHalfOpenState();
            assertEquals(CircuitBreaker.State.HALF_OPEN, breaker.getState());
            assertEquals(SETTLED, fetchStatus(payments, breaker, "settled"));
            assertEquals(CircuitBreaker.State.CLOSED, breaker.getState());
            assertEquals(4, downstreamCalls.get());
        } finally {
            stub.stop(0);
        }
    }
    @Test
    void maintenanceProbeReopensHalfOpenBreaker() throws IOException {
        AtomicInteger downstreamCalls = new AtomicInteger();
        HttpServer stub = startStub(downstreamCalls);

        try (var context = startApplication(stub)) {
            var payments = context.getBean(PaymentService.class);
            CircuitBreaker breaker = newBreaker();

            // Step 1: Explicitly move the breaker to OPEN.
            breaker.transitionToOpenState();
            assertEquals(CircuitBreaker.State.OPEN, breaker.getState());

            // Step 2: Move the breaker to HALF_OPEN.
            breaker.transitionToHalfOpenState();
            assertEquals(CircuitBreaker.State.HALF_OPEN, breaker.getState());

            // Step 3: Maintenance probe returns HTTP 200,
            // but semantic screening identifies a failure.
            assertThrows(SemanticFailureException.class,
                    () -> fetchStatus(payments, breaker, "maintenance"));

            assertEquals(1, downstreamCalls.get());
            assertEquals(CircuitBreaker.State.OPEN, breaker.getState());

            // Step 4: Another request must be rejected.
            assertThrows(CallNotPermittedException.class,
                    () -> fetchStatus(payments, breaker, "settled"));

            assertEquals(1, downstreamCalls.get());

            // Step 5: Try another HALF_OPEN probe with a healthy response.
            breaker.transitionToHalfOpenState();
            assertEquals(CircuitBreaker.State.HALF_OPEN, breaker.getState());

            assertEquals(SETTLED, fetchStatus(payments, breaker, "settled"));

            assertEquals(CircuitBreaker.State.CLOSED, breaker.getState());
            assertEquals(2, downstreamCalls.get());

        } finally {
            stub.stop(0);
        }
    }

    /**
     * The caller sees the same answers in both orders until the breaker opens.
     * Only a fallback after the breaker lets it count the outage and stop the calls.
     */
    @Test
    void fallbackBelongsAfterTheBreaker() throws IOException {
        AtomicInteger downstreamCalls = new AtomicInteger();
        HttpServer stub = startStub(downstreamCalls);

        try (var context = startApplication(stub)) {
            var payments = context.getBean(PaymentService.class);

            // Ordering pitfall: the fallback runs first, so the breaker only sees successes.
            CircuitBreaker hidden = newBreaker();
            assertEquals(DECLINED, fallbackBeforeBreaker(payments, hidden, "declined"));
            for (int call = 0; call < 2; call++) {
                assertEquals(UNKNOWN, fallbackBeforeBreaker(payments, hidden, "maintenance"));
            }
            assertEquals(3, hidden.getMetrics().getNumberOfSuccessfulCalls());
            assertEquals(0, hidden.getMetrics().getNumberOfFailedCalls());
            assertEquals(CircuitBreaker.State.CLOSED, hidden.getState());

            // The vendor is down, and the next request still reaches it.
            int before = downstreamCalls.get();
            assertEquals(UNKNOWN, fallbackBeforeBreaker(payments, hidden, "maintenance"));
            assertEquals(1, downstreamCalls.get() - before);

            // Recommended order: the breaker sees the failure, then the caller gets the fallback.
            CircuitBreaker breaker = newBreaker();
            assertEquals(DECLINED, fallbackAfterBreaker(payments, breaker, "declined"));
            assertEquals(1, breaker.getMetrics().getNumberOfSuccessfulCalls());
            assertEquals(0, breaker.getMetrics().getNumberOfFailedCalls());
            assertEquals(CircuitBreaker.State.CLOSED, breaker.getState());
            for (int call = 0; call < 2; call++) {
                assertEquals(UNKNOWN, fallbackAfterBreaker(payments, breaker, "maintenance"));
            }
            assertEquals(1, breaker.getMetrics().getNumberOfSuccessfulCalls());
            assertEquals(2, breaker.getMetrics().getNumberOfFailedCalls());
            assertEquals(CircuitBreaker.State.OPEN, breaker.getState());

            // Rejected without a vendor call. The fallback only covers semantic failures,
            // so the rejection is not reported as an unknown status.
            before = downstreamCalls.get();
            assertThrows(CallNotPermittedException.class,
                    () -> fallbackAfterBreaker(payments, breaker, "maintenance"));
            assertEquals(0, downstreamCalls.get() - before);
        } finally {
            stub.stop(0);
        }
    }

    /**
     * Caching before the breaker replays one vendor failure through it for every
     * subscriber, so a single outage opens a two-call window. Caching after the
     * breaker still replays the error to each subscriber, but the breaker only
     * measures the one vendor call. The cache is local to this test; payment
     * statuses are too time-sensitive to cache indefinitely.
     */
    @Test
    void cachePlacementChangesWhatTheBreakerMeasures() throws IOException {
        AtomicInteger downstreamCalls = new AtomicInteger();
        HttpServer stub = startStub(downstreamCalls);

        try (var context = startApplication(stub)) {
            var payments = context.getBean(PaymentService.class);

            CircuitBreaker cachedBeforeBreaker = newTwoCallBreaker();
            Mono<String> replayThroughBreaker = payments.fetchStatus("maintenance")
                    .cache()
                    .transformDeferred(CircuitBreakerOperator.of(cachedBeforeBreaker));
            int before = downstreamCalls.get();
            for (int call = 0; call < 2; call++) {
                assertThrows(SemanticFailureException.class, () -> replayThroughBreaker.block(TIMEOUT));
            }
            assertEquals(1, downstreamCalls.get() - before);
            assertEquals(2, cachedBeforeBreaker.getMetrics().getNumberOfFailedCalls());
            assertEquals(CircuitBreaker.State.OPEN, cachedBeforeBreaker.getState());

            CircuitBreaker breakerBeforeCache = newTwoCallBreaker();
            Mono<String> replayAfterBreaker = payments.fetchStatus("maintenance")
                    .transformDeferred(CircuitBreakerOperator.of(breakerBeforeCache))
                    .cache();
            before = downstreamCalls.get();
            for (int call = 0; call < 2; call++) {
                assertThrows(SemanticFailureException.class, () -> replayAfterBreaker.block(TIMEOUT));
            }
            assertEquals(1, downstreamCalls.get() - before);
            assertEquals(1, breakerBeforeCache.getMetrics().getNumberOfFailedCalls());
            assertEquals(CircuitBreaker.State.CLOSED, breakerBeforeCache.getState());
        } finally {
            stub.stop(0);
        }
    }

    private static String fetchStatus(PaymentService payments, CircuitBreaker breaker, String id) {
        return payments.fetchStatus(id)
                .transformDeferred(CircuitBreakerOperator.of(breaker))
                .block(TIMEOUT);
    }

    /** Pitfall: do not copy this order. */
    private static String fallbackBeforeBreaker(PaymentService payments, CircuitBreaker breaker, String id) {
        return payments.fetchStatus(id)
                .onErrorReturn(SemanticFailureException.class, UNKNOWN)
                .transformDeferred(CircuitBreakerOperator.of(breaker))
                .block(TIMEOUT);
    }

    private static String fallbackAfterBreaker(PaymentService payments, CircuitBreaker breaker, String id) {
        return payments.fetchStatus(id)
                .transformDeferred(CircuitBreakerOperator.of(breaker))
                .onErrorReturn(SemanticFailureException.class, UNKNOWN)
                .block(TIMEOUT);
    }

    /** Small explicit window: 2 failures in 3 calls opens the breaker. */
    private static CircuitBreaker newBreaker() {
        return CircuitBreaker.of("payments", CircuitBreakerConfig.custom()
                .slidingWindowSize(3)
                .minimumNumberOfCalls(3)
                .failureRateThreshold(50)
                .permittedNumberOfCallsInHalfOpenState(1)
                .build());
    }

    /** A two-call window that opens when both calls record failures. */
    private static CircuitBreaker newTwoCallBreaker() {
        return CircuitBreaker.of("payments", CircuitBreakerConfig.custom()
                .slidingWindowSize(2)
                .minimumNumberOfCalls(2)
                .failureRateThreshold(100)
                .build());
    }

    private static HttpServer startStub(AtomicInteger downstreamCalls) throws IOException {
        HttpServer stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        Map.of("settled", SETTLED, "declined", DECLINED, "maintenance", MAINTENANCE)
                .forEach((id, body) -> stub.createContext("/fake-downstream/payments/" + id, exchange -> {
                    downstreamCalls.incrementAndGet();
                    try (exchange) {
                        byte[] json = body.getBytes(StandardCharsets.UTF_8);
                        exchange.getResponseHeaders().set("Content-Type", "application/json");
                        exchange.sendResponseHeaders(200, json.length);
                        exchange.getResponseBody().write(json);
                    }
                }));
        stub.start();
        return stub;
    }

    private static ConfigurableApplicationContext startApplication(HttpServer stub) {
        return new SpringApplicationBuilder(PaymentApplication.class)
                .web(WebApplicationType.NONE)
                .run("--example.downstream-base-url=http://127.0.0.1:" + stub.getAddress().getPort(),
                        "--resilience.semantic.provider=heuristic");
    }
}
