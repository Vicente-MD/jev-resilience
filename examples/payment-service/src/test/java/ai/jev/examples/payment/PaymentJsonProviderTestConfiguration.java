// SPDX-License-Identifier: MIT

package ai.jev.examples.payment;

import ai.jev.resilience.detector.SemanticFailureDetector;
import ai.jev.resilience.spi.SemanticDetectorProvider;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Registers the fictional payment JSON detector for integration tests.
 */
@Configuration(proxyBeanMethods = false)
class PaymentJsonProviderTestConfiguration {

    /**
     * Creates the test-only semantic detector provider.
     *
     * @param objectMapper Jackson mapper used to parse vendor responses
     * @return provider registered under the {@code custom-json} identifier
     */
    @Bean
    SemanticDetectorProvider customJsonSemanticProvider(ObjectMapper objectMapper) {
        return new SemanticDetectorProvider() {
            @Override
            public String id() {
                return "custom-json";
            }

            @Override
            public SemanticFailureDetector create() {
                return new PaymentJsonDetector(objectMapper);
            }
        };
    }
}