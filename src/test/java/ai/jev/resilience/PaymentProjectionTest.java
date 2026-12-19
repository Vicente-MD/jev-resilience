// SPDX-License-Identifier: MIT

package ai.jev.resilience;

import ai.jev.resilience.annotation.SemanticCircuitBreaker;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class PaymentProjectionTest {
    @Test
    void sendsOnlyProjectedPaymentFieldsToCustomDetector() throws IOException {
        Payment payment = new Payment("APPROVED", "VENDOR-42", "fake-customer-123");
        PaymentStatus expected = new PaymentStatus(payment.status(), payment.vendorCode());

        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(new MockResponse().setHeader("Content-Type", "application/json").setBody("""
                    {"results":[{"confidence":0.91,"bad":false}]}
                    """));

            new ApplicationContextRunner().withUserConfiguration(TestApplication.class)
                    .withPropertyValues(
                            "resilience.semantic.provider=custom",
                            "resilience.semantic.timeout=5s",
                            "resilience.semantic.fail-open=false",
                            "resilience.semantic.providers.custom.base-url=" + server.url("/classify"),
                            "resilience.semantic.providers.custom.request-template="
                                    + "{\"inputs\":[\"{{responseBody}}\",\"{{operation}}\"],\"version\":2}",
                            "resilience.semantic.providers.custom.score-pointer=/results/0/confidence",
                            "resilience.semantic.providers.custom.failure-pointer=/results/0/bad")
                    .run(context -> {
                        PaymentService service = context.getBean(PaymentService.class);
                        StepVerifier.create(service.screenStatus(payment))
                                .expectNext(expected)
                                .expectComplete()
                                .verify(Duration.ofSeconds(10));

                        RecordedRequest request = server.takeRequest(5, TimeUnit.SECONDS);
                        assertThat(request).isNotNull();
                        assertThat(request.getPath()).isEqualTo("/classify");
                        String requestBody = request.getBody().readUtf8();
                        assertThat(requestBody).doesNotContain("customerId", payment.customerId());

                        ObjectMapper mapper = context.getBean(ObjectMapper.class);
                        JsonNode body = mapper.readTree(requestBody);
                        JsonNode screenedPayment = mapper.readTree(body.at("/inputs/0").textValue());
                        assertThat(screenedPayment).isEqualTo(mapper.createObjectNode()
                                .put("status", expected.status())
                                .put("vendorCode", expected.vendorCode()));
                    });
        }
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
        public Mono<PaymentStatus> screenStatus(Payment payment) {
            // Project before emitting because screening sends the emitted value to the detector.
            // Removing customer fields afterward would be too late.
            return Mono.just(new PaymentStatus(payment.status(), payment.vendorCode()));
        }
    }

    record Payment(String status, String vendorCode, String customerId) {
    }

    record PaymentStatus(String status, String vendorCode) {
    }
}
