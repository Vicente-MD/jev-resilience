// SPDX-License-Identifier: MIT

package ai.jev.resilience.client;

import ai.jev.resilience.config.JevResilienceProperties;
import ai.jev.resilience.detector.SemanticContext;
import ai.jev.resilience.detector.SemanticFailureDetector;
import ai.jev.resilience.detector.SemanticVerdict;
import ai.jev.resilience.provider.SystemOneDetector;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.util.Map;

/** Non-blocking detector using TypeSafe Jev's System One API. */
public class JevEvaluationService implements SemanticFailureDetector {
    private static final Logger log = LoggerFactory.getLogger(JevEvaluationService.class);
    private final SystemOneDetector detector;
    private final JevResilienceProperties properties;

    public JevEvaluationService(WebClient.Builder builder, JevResilienceProperties properties) {
        this.properties = properties;
        WebClient client = builder.clone()
                .baseUrl(properties.getBaseUrl())
                .defaultCookies(Map::clear)
                .defaultHeaders(headers -> {
                    headers.clear();
                    headers.setBearerAuth(properties.getApiKey());
                })
                .build();
        this.detector = new SystemOneDetector(client, "/v1/systemone", properties.getModel(),
                properties.getQuestionKey(), properties.getInstructions());
    }

    /**
     * Evaluates a payload directly using the legacy Jev client contract.
     *
     * @param payload the stringified response body
     * @return the failure probability, or zero if the evaluation failed
     */
    public Mono<Double> evaluateSilentFailure(String payload) {
        return Mono.defer(() -> evaluate(payload, new SemanticContext("JevEvaluationService")))
                .timeout(properties.getTimeout())
                .map(SemanticVerdict::score)
                .defaultIfEmpty(0.0)
                .doOnError(error -> log.warn("Jev evaluation failed, returning 0.0 ({})",
                        error.getClass().getSimpleName()))
                .onErrorReturn(0.0);
    }

    @Override
    public Mono<SemanticVerdict> evaluate(String responseBody, SemanticContext context) {
        return detector.evaluate(responseBody, context);
    }
}
