// SPDX-License-Identifier: MIT

package ai.jev.resilience;

import ai.jev.resilience.annotation.SemanticCircuitBreaker;
import ai.jev.resilience.exception.SemanticEvaluationException;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.io.IOException;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class DetectorRateLimitTest {
    private static final Payment PAYMENT = new Payment("APPROVED", "VENDOR-42");
    private static final Duration VERIFY_TIMEOUT = Duration.ofSeconds(10);

    @Test
    void returnsOriginalPaymentWhenFailOpenIsEnabled() throws IOException {
        try (MockWebServer server = new MockWebServer()) {
            startRateLimitedDetector(server);

            contextRunner(server, true).run(context -> {
                PaymentService service = context.getBean(PaymentService.class);
                StepVerifier.create(service.pay())
                        .expectNext(PAYMENT)
                        .expectComplete()
                        .verify(VERIFY_TIMEOUT);

                assertThat(server.getRequestCount()).isEqualTo(1);
            });
        }
    }

    @Test
    void reportsRateLimitWithoutResponseBodyWhenFailOpenIsDisabled() throws IOException {
        try (MockWebServer server = new MockWebServer()) {
            startRateLimitedDetector(server);

            contextRunner(server, false).run(context -> {
                PaymentService service = context.getBean(PaymentService.class);
                StepVerifier.create(service.pay())
                        .expectErrorSatisfies(error -> assertThat(error)
                                .isExactlyInstanceOf(SemanticEvaluationException.class)
                                .hasMessageContaining("HTTP 429")
                                .hasMessageNotContaining("private-marker")
                                .hasNoCause())
                        .verify(VERIFY_TIMEOUT);

                assertThat(server.getRequestCount()).isEqualTo(1);
            });
        }
    }

    private static void startRateLimitedDetector(MockWebServer server) throws IOException {
        server.start();
        // The score looks like a confident verdict, but a 429 body must never be read as one.
        server.enqueue(new MockResponse()
                .setResponseCode(429)
                .setHeader("Content-Type", "application/json")
                .setBody("""
                        {"score":0.99,"detail":"private-marker"}
                        """));
    }

    private static ApplicationContextRunner contextRunner(MockWebServer server, boolean failOpen) {
        return new ApplicationContextRunner().withUserConfiguration(TestApplication.class)
                .withPropertyValues(
                        "resilience.semantic.provider=custom",
                        "resilience.semantic.timeout=5s",
                        "resilience.semantic.fail-open=" + failOpen,
                        "resilience.semantic.providers.custom.base-url=" + server.url("/classify"),
                        "resilience.semantic.providers.custom.request-template="
                                + "{\"input\":\"{{responseBody}}\"}",
                        "resilience.semantic.providers.custom.score-pointer=/score");
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    static class TestApplication {
        @Bean
        PaymentService paymentService() {
            return new PaymentService();
        }
    }

    static class PaymentService {
        @SemanticCircuitBreaker
        public Mono<Payment> pay() {
            return Mono.just(PAYMENT);
        }
    }

    record Payment(String status, String vendorCode) {
    }
}
