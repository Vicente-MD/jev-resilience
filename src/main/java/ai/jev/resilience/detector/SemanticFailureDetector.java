// SPDX-License-Identifier: MIT

package ai.jev.resilience.detector;

import reactor.core.publisher.Mono;

/** Classifies a payload without blocking the reactive pipeline. */
@FunctionalInterface
public interface SemanticFailureDetector {
    /**
     * Emits exactly one verdict, or an error if evaluation is unavailable.
     * Refusals and invalid or missing probabilities are evaluation errors.
     *
     * @param responseBody the emitted String or JSON-serialized value
     * @param context the annotated operation
     * @return the asynchronous verdict
     */
    Mono<SemanticVerdict> evaluate(String responseBody, SemanticContext context);
}
