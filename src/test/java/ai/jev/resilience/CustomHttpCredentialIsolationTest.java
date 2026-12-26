// SPDX-License-Identifier: MIT

package ai.jev.resilience;

import ai.jev.resilience.detector.SemanticContext;
import ai.jev.resilience.detector.SemanticVerdict;
import ai.jev.resilience.provider.CustomHttpDetector;
import com.fasterxml.jackson.databind.ObjectMapper;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.Test;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.test.StepVerifier;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class CustomHttpCredentialIsolationTest {
    private static final Duration WAIT = Duration.ofSeconds(10);

    @Test
    void customHttpDetectorKeepsPaymentCredentialsOutAndLeavesSharedBuilderUnchanged() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(new MockResponse()
                    .setHeader("Content-Type", "application/json")
                    .setBody("{\"score\":0.02,\"failure\":false,\"reason\":\"healthy\"}"));
            server.enqueue(new MockResponse()
                    .setHeader("Content-Type", "application/json")
                    .setBody("{\"status\":\"accepted\"}"));

            WebClient.Builder sharedBuilder = WebClient.builder()
                    .defaultHeader("Authorization", "Bearer payment-test-token")
                    .defaultCookie("session", "payment-test-cookie");

            var detector = new CustomHttpDetector(sharedBuilder,
                    server.url("/classify").uri(),
                    "detector-test-key",
                    "X-Detector-Key",
                    "",
                    new ObjectMapper().readTree("{\"body\":\"{{responseBody}}\"}"),
                    "/score",
                    "/failure",
                    "/reason");

            StepVerifier.create(detector.evaluate("{\"status\":\"accepted\"}",
                            new SemanticContext("PaymentService.fetchStatus()")))
                    .expectNext(new SemanticVerdict(0.02, false, "healthy"))
                    .expectComplete()
                    .verify(WAIT);

            RecordedRequest detectorRequest = server.takeRequest(5, TimeUnit.SECONDS);
            assertThat(detectorRequest).isNotNull();
            assertThat(detectorRequest.getHeader("Authorization")).isNull();
            assertThat(detectorRequest.getHeader("Cookie")).isNull();
            assertThat(detectorRequest.getHeader("X-Detector-Key")).isEqualTo("detector-test-key");

            WebClient paymentClient = sharedBuilder.build();
            StepVerifier.create(paymentClient.get()
                            .uri(server.url("/payments").uri())
                            .retrieve()
                            .bodyToMono(String.class))
                    .expectNext("{\"status\":\"accepted\"}")
                    .expectComplete()
                    .verify(WAIT);

            RecordedRequest paymentRequest = server.takeRequest(5, TimeUnit.SECONDS);
            assertThat(paymentRequest).isNotNull();
            assertThat(paymentRequest.getHeader("Authorization")).isEqualTo("Bearer payment-test-token");
            assertThat(paymentRequest.getHeader("Cookie")).contains("session=payment-test-cookie");
            assertThat(paymentRequest.getHeader("X-Detector-Key")).isNull();

            assertThat(server.getRequestCount()).isEqualTo(2);
        }
    }
}
