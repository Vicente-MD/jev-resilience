// SPDX-License-Identifier: MIT
package ai.jev.examples.payment;

import ai.jev.resilience.detector.SemanticContext;
import ai.jev.resilience.detector.SemanticFailureDetector;
import ai.jev.resilience.detector.SemanticVerdict;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import reactor.core.publisher.Mono;

/**
 * Classifies responses from a fictional payment vendor using its JSON error codes.
 *
 * <p>Only {@code GATEWAY_UNAVAILABLE} is treated as a semantic failure.
 * Business declines such as {@code LIMIT_EXCEEDED} remain valid responses.</p>
 */
final class PaymentJsonDetector implements SemanticFailureDetector {

    private static final String GATEWAY_UNAVAILABLE = "GATEWAY_UNAVAILABLE";

    private final ObjectMapper objectMapper;

    PaymentJsonDetector(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /**
     * Evaluates a vendor response and emits one semantic verdict.
     *
     * <p>Malformed JSON or an unexpected JSON structure produces an error
     * signal. The starter applies its configured evaluation-error policy.</p>
     *
     * @param responseBody raw response body returned by the payment vendor
     * @param context      context of the annotated operation
     * @return a publisher containing the semantic verdict or an evaluation error
     */
    @Override
    public Mono<SemanticVerdict> evaluate(String responseBody, SemanticContext context) {
        return Mono.fromCallable(() -> {
            JsonNode root = objectMapper.readTree(responseBody);
            if (root == null || !root.isObject()) {
                throw new IllegalArgumentException("Expected a JSON object from the payment vendor");
            }
            String responseCode = root.path("code").asText("");
            if (GATEWAY_UNAVAILABLE.equals(responseCode)) {
                return new SemanticVerdict(1.0, true, "Payment gateway unavailable");
            }
            return new SemanticVerdict(0.0, false, "No configured gateway failure code");
        });
    }
}