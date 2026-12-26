// SPDX-License-Identifier: MIT

package ai.jev.examples.payment;

import ai.jev.resilience.exception.SemanticEvaluationException;
import ai.jev.resilience.exception.SemanticFailureException;
import com.sun.net.httpserver.HttpServer;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.reactor.circuitbreaker.operator.CircuitBreakerOperator;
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

/**
 * Integration tests for the test-only custom JSON semantic provider.
 *
 * <p>Uses a local HTTP server to simulate responses from a fictional
 * payment vendor without making external requests.</p>
 *
 * <p>Run: ./mvnw -f examples/payment-service/pom.xml -Dtest=PaymentJsonProviderTest test</p>
 */
class PaymentJsonProviderTest {

    private static final Duration BLOCK_TIMEOUT = Duration.ofSeconds(5);

    @Test
    void classifiesVendorJsonResponses() throws IOException {
        String settledResponse = "{\"status\":\"settled\",\"code\":\"SUCCESS\"}";
        String declinedResponse = "{\"status\":\"declined\",\"code\":\"LIMIT_EXCEEDED\",\"message\":\"Payment failed\"}";
        String unavailableResponse = "{\"status\":\"error\",\"code\":\"GATEWAY_UNAVAILABLE\",\"message\":\"Please try again\"}";
        String malformedResponse = "{\"status\":\"error\",\"code\":";

        HttpServer stubServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        Map.of("settled", settledResponse, "declined", declinedResponse, "unavailable", unavailableResponse, "malformed", malformedResponse)
        		.forEach((paymentId, responseBody) -> stubServer.createContext("/fake-downstream/payments/" + paymentId, exchange -> {
        			try (exchange) {
        				byte[] responseBytes = responseBody.getBytes(StandardCharsets.UTF_8);
        				exchange.getResponseHeaders().set("Content-Type", "application/json");
        				exchange.sendResponseHeaders(200, responseBytes.length);
        				exchange.getResponseBody().write(responseBytes);
        			}
        		}));
        stubServer.createContext("/fake-downstream/payments/unavailable-http-503", exchange -> {
        	try (exchange) {
        		byte[] responseBytes = unavailableResponse.getBytes(StandardCharsets.UTF_8);
        		exchange.getResponseHeaders().set("Content-Type", "application/json");
        		exchange.sendResponseHeaders(503, responseBytes.length);
        		exchange.getResponseBody().write(responseBytes);
        	}
        });
        stubServer.start();

        try (var context = new SpringApplicationBuilder(PaymentApplication.class, PaymentJsonProviderTestConfiguration.class)
        		.web(WebApplicationType.NONE)
        		.run("--example.downstream-base-url=http://127.0.0.1:" + stubServer.getAddress().getPort(),
        				"--resilience.semantic.provider=custom-json",
        				"--resilience.semantic.fail-open=false")) {
        	
        	var paymentService = context.getBean(PaymentService.class);

        	// A successful payment passes through unchanged.
        	assertEquals(settledResponse, paymentService.fetchStatus("settled").block(BLOCK_TIMEOUT));

        	// A business decline passes through despite containing "failed".
        	assertEquals(declinedResponse, paymentService.fetchStatus("declined").block(BLOCK_TIMEOUT));

        	// One breaker for the whole sequence: an unreadable verdict must not open it,
        	// while vendor outages, semantic (HTTP 200) and HTTP 503 alike, still do.
        	CircuitBreaker breaker = CircuitBreaker.of("payments", CircuitBreakerConfig.custom()
        			.slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
        			.slidingWindowSize(2)
        			.minimumNumberOfCalls(2)
        			.failureRateThreshold(100)
        			.ignoreExceptions(SemanticEvaluationException.class)
        			.build());

        	// Malformed JSON produces an evaluation error when fail-open is disabled.
        	// Ignoring an exception only keeps it out of the breaker's metrics: the
        	// breaker still rethrows it, so the caller sees the fail-closed error.
        	assertThrows(SemanticEvaluationException.class, () -> fetchStatus(paymentService, breaker, "malformed"));
        	assertEquals(0, breaker.getMetrics().getNumberOfBufferedCalls());
        	assertEquals(CircuitBreaker.State.CLOSED, breaker.getState());

        	// A gateway outage reported in an HTTP 200 is a semantic failure and counts.
        	assertThrows(SemanticFailureException.class, () -> fetchStatus(paymentService, breaker, "unavailable"));
        	assertEquals(1, breaker.getMetrics().getNumberOfFailedCalls());
        	assertEquals(CircuitBreaker.State.CLOSED, breaker.getState());

        	// An HTTP 503 reaches the caller as an HTTP error and counts by default,
        	// so two real outages out of two calls open the breaker.
        	var httpUnavailable = assertThrows(WebClientResponseException.class,
        			() -> fetchStatus(paymentService, breaker, "unavailable-http-503"));
        	assertEquals(503, httpUnavailable.getStatusCode().value());
        	assertEquals(2, breaker.getMetrics().getNumberOfFailedCalls());
        	assertEquals(CircuitBreaker.State.OPEN, breaker.getState());
        } finally {
        	stubServer.stop(0);
        }
    }

    private static String fetchStatus(PaymentService paymentService, CircuitBreaker breaker, String paymentId) {
        return paymentService.fetchStatus(paymentId)
                .transformDeferred(CircuitBreakerOperator.of(breaker))
                .block(BLOCK_TIMEOUT);
    }
}