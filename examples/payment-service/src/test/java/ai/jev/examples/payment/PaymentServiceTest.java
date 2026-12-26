// SPDX-License-Identifier: MIT

package ai.jev.examples.payment;

import ai.jev.resilience.exception.SemanticFailureException;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.Mono;
import reactor.util.retry.Retry;


import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;


class PaymentServiceTest {
    @Test
    void distinguishesHttpErrorsFromSemanticFailures() throws IOException {
        String settled = "{\"status\":\"settled\"}";
        String declined = "{\"status\":\"declined\",\"code\":\"LIMIT_EXCEEDED\"}";
        String maintenance = "{\"status\":\"error\",\"message\":\"Payment system under maintenance\"}";
        Duration timeout = Duration.ofSeconds(5);

        HttpServer stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        Map.of("settled", settled, "declined", declined, "maintenance", maintenance)
                .forEach((id, body) -> stub.createContext("/fake-downstream/payments/" + id, exchange -> {
                    try (exchange) {
                        byte[] json = body.getBytes(StandardCharsets.UTF_8);
                        exchange.getResponseHeaders().set("Content-Type", "application/json");
                        exchange.sendResponseHeaders(200, json.length);
                        exchange.getResponseBody().write(json);
                    }
                }));
        stub.createContext("/fake-downstream/payments/maintenance-http-503", exchange -> {
            try (exchange) {
                byte[] json = maintenance.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(503, json.length);
                exchange.getResponseBody().write(json);
            }
        });
        // HTTP 200 with no body at all: a success status carrying no payment status.
        stub.createContext("/fake-downstream/payments/empty", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, -1);
            }
        });
        // Returns 503 on the first request, then 200 with the settled body.
        AtomicInteger flakyCount = new AtomicInteger();
        stub.createContext("/fake-downstream/payments/flaky", exchange -> {
            try (exchange) {
                int status = flakyCount.incrementAndGet() == 1 ? 503 : 200;
                byte[] json = settled.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, json.length);
                exchange.getResponseBody().write(json);
            }
        });
        // HTTP 200 maintenance body, with its requests counted.
        AtomicInteger maintenanceCount = new AtomicInteger();
        stub.createContext("/fake-downstream/payments/maintenance-counted", exchange -> {
            try (exchange) {
                maintenanceCount.incrementAndGet();
                byte[] json = maintenance.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, json.length);
                exchange.getResponseBody().write(json);
            }
        });
        stub.start();

        try (var context = new SpringApplicationBuilder(PaymentApplication.class)
                .web(WebApplicationType.NONE)
                .run("--example.downstream-base-url=http://127.0.0.1:" + stub.getAddress().getPort(),
                        "--resilience.semantic.provider=heuristic")) {
            var payments = context.getBean(PaymentService.class);
            assertEquals(settled, payments.fetchStatus("settled").block(timeout));
            assertEquals(declined, payments.fetchStatus("declined").block(timeout));

            var unavailable = payments.fetchStatus("maintenance");
            var httpUnavailable = payments.fetchStatus("maintenance-http-503");
            var exception = assertThrows(
                    WebClientResponseException.class,
                    () -> httpUnavailable.block(timeout)
            );
            assertEquals(503, exception.getStatusCode().value());
            assertThrows(SemanticFailureException.class, () -> unavailable.block(timeout));

            // The empty 200 completes without emitting: neither a status nor an error,
            // so a caller that only handles values/errors would silently lose the payment.
            assertTrue(payments.fetchStatus("empty").blockOptional(timeout).isEmpty());

            // Caller-side guard: turn "no status" into a specific application error.
            var missing = assertThrows(
                    MissingPaymentStatusException.class,
                    () -> requireStatus(payments, "empty").block(timeout)
            );
            assertEquals(
                    "Payment status missing: vendor returned HTTP 200 with no body",
                    missing.getMessage()
            );

            // The same guard leaves a real decline untouched: it is a status, not an absence.
            assertEquals(declined, requireStatus(payments, "declined").block(timeout));

            // Retry once, only on HTTP 503. This is safe for a read-only GET.
            // Don't copy it to a charge POST: retrying could charge twice.
            Retry retryOn503 = Retry.max(1)
                    .filter(e -> e instanceof WebClientResponseException.ServiceUnavailable);

            assertEquals(settled, payments.fetchStatus("flaky").retryWhen(retryOn503).block(timeout));
            assertEquals(2, flakyCount.get());

            var guarded = payments.fetchStatus("maintenance-counted").retryWhen(retryOn503);
            assertThrows(SemanticFailureException.class, () -> guarded.block(timeout));
            assertEquals(1, maintenanceCount.get());
        } finally {
            stub.stop(0);
        }
    }

    /**
     * How a caller guards against an HTTP 200 with no body: {@code switchIfEmpty}
     * converts the empty completion into an explicit, application-level error
     * instead of letting the payment status vanish silently.
     */
    private static Mono<String> requireStatus(PaymentService payments, String id) {
        return payments.fetchStatus(id)
                .switchIfEmpty(Mono.error(new MissingPaymentStatusException(
                        "Payment status missing: vendor returned HTTP 200 with no body")));
    }

    /** Raised when the vendor answers HTTP 200 but sends no payment status. */
    static class MissingPaymentStatusException extends RuntimeException {
        MissingPaymentStatusException(String message) {
            super(message);
        }
    }
}
