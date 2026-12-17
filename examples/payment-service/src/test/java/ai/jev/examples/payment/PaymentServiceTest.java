// SPDX-License-Identifier: MIT

package ai.jev.examples.payment;

import ai.jev.resilience.exception.SemanticFailureException;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.web.reactive.function.client.WebClientResponseException;


import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;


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
        } finally {
            stub.stop(0);
        }
    }
}
