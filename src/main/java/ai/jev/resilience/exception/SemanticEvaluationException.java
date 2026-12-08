// SPDX-License-Identifier: MIT

package ai.jev.resilience.exception;

import org.springframework.web.reactive.function.client.WebClientResponseException;

/** Raised when semantic evaluation is unavailable and fail-open is disabled. */
public class SemanticEvaluationException extends RuntimeException {
    public SemanticEvaluationException(Throwable failure) {
        // Provider exception messages and causes may contain URLs, query strings, or bodies.
        super("Semantic failure detection unavailable (" + describeFailure(failure) + ")");
    }

    /**
     * @param failure the evaluation error
     * @return a diagnostic that excludes the provider's error message and response body
     */
    public static String describeFailure(Throwable failure) {
        if (failure instanceof WebClientResponseException http) {
            return "HTTP " + http.getStatusCode().value();
        }
        return failure == null ? "unknown error" : failure.getClass().getSimpleName();
    }
}
