// SPDX-License-Identifier: MIT

package ai.jev.resilience.exception;

import java.util.Locale;

/** Raised when a provider reports a semantic failure above the configured threshold. */
public class SemanticFailureException extends RuntimeException {

    private final double confidenceScore;
    private final String payloadSnippet;

    public SemanticFailureException(double confidenceScore, String payloadSnippet) {
        // The payload is deliberately left out: exception messages end up in logs.
        super(String.format(Locale.ROOT, "Semantic Circuit Breaker tripped: confidence=%.3f indicates a silent failure",
                confidenceScore));
        this.confidenceScore = confidenceScore;
        this.payloadSnippet = payloadSnippet;
    }

    /** The detector confidence score (0.0-1.0) that triggered this exception. */
    public double getConfidenceScore() {
        return confidenceScore;
    }

    /** @return the explicitly retained payload, which may contain sensitive data, or null */
    public String getPayloadSnippet() {
        return payloadSnippet;
    }
}
