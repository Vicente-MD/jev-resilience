// SPDX-License-Identifier: MIT

package ai.jev.examples.payment;

import ai.jev.resilience.exception.SemanticEvaluationException;
import ai.jev.resilience.exception.SemanticFailureException;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;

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

        	// A gateway outage is classified as a semantic failure.
        	assertThrows(SemanticFailureException.class, () -> paymentService.fetchStatus("unavailable").block(BLOCK_TIMEOUT));

        	// Malformed JSON produces an evaluation error when fail-open is disabled.
        	assertThrows(SemanticEvaluationException.class, () -> paymentService.fetchStatus("malformed").block(BLOCK_TIMEOUT));
        } finally {
        	stubServer.stop(0);
        }
    }
}