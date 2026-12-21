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

    @Test
    void breakerOpensOnSemanticFailuresAndRecovers() throws IOException {
        String settled = "{\"status\":\"settled\"}";
        String declined = "{\"status\":\"declined\",\"code\":\"LIMIT_EXCEEDED\"}";
        String maintenance = "{\"status\":\"error\",\"message\":\"Payment system under maintenance\"}";
        AtomicInteger downstreamCalls = new AtomicInteger();

        HttpServer stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        Map.of("settled", settled, "declined", declined, "maintenance", maintenance)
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

        try (var context = new SpringApplicationBuilder(PaymentApplication.class)
                .web(WebApplicationType.NONE)
                .run("--example.downstream-base-url=http://127.0.0.1:" + stub.getAddress().getPort(),
                        "--resilience.semantic.provider=heuristic")) {
            var payments = context.getBean(PaymentService.class);
            // Small explicit window: 2 failures in 3 calls opens the breaker.
            CircuitBreaker breaker = CircuitBreaker.of("payments", CircuitBreakerConfig.custom()
                    .slidingWindowSize(3)
                    .minimumNumberOfCalls(3)
                    .failureRateThreshold(50)
                    .permittedNumberOfCallsInHalfOpenState(1)
                    .build());

            assertEquals(CircuitBreaker.State.CLOSED, breaker.getState());

            // A legitimate decline passes through and is not a failure.
            assertEquals(declined, fetchStatus(payments, breaker, "declined"));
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
            assertEquals(settled, fetchStatus(payments, breaker, "settled"));
            assertEquals(CircuitBreaker.State.CLOSED, breaker.getState());
            assertEquals(4, downstreamCalls.get());
        } finally {
            stub.stop(0);
        }
    }

    private static String fetchStatus(PaymentService payments, CircuitBreaker breaker, String id) {
        return payments.fetchStatus(id)
                .transformDeferred(CircuitBreakerOperator.of(breaker))
                .block(TIMEOUT);
    }
}
