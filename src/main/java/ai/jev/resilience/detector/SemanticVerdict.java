// SPDX-License-Identifier: MIT

package ai.jev.resilience.detector;

/**
 * A detector's classification.
 *
 * @param score evidence for downstream failure, from zero (healthy) to one (failure)
 * @param isFailure whether the provider classified the payload as a failure
 * @param reason optional explanation, or null
 */
public record SemanticVerdict(double score, boolean isFailure, String reason) {
    public SemanticVerdict {
        if (!Double.isFinite(score) || score < 0 || score > 1) {
            throw new IllegalArgumentException("Semantic score must be between 0 and 1");
        }
    }

    /**
     * Builds a verdict from a score-only service. The score must increase with likelihood of
     * downstream failure. Any positive score is eligible for the application threshold check.
     *
     * @param score confidence that the payload represents a failure
     * @return the verdict
     */
    public static SemanticVerdict fromScore(double score) {
        return new SemanticVerdict(score, score > 0, null);
    }
}
