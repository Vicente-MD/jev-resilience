// SPDX-License-Identifier: MIT

package ai.jev.resilience.provider;

import ai.jev.resilience.detector.SemanticVerdict;
import com.fasterxml.jackson.databind.JsonNode;

final class HttpVerdictReader {
    private HttpVerdictReader() {}

    static SemanticVerdict read(JsonNode score, JsonNode failure, JsonNode reason) {
        if (!score.isNumber()) {
            throw new IllegalArgumentException("Detector response must contain a numeric score");
        }
        if (failure != null && !failure.isBoolean()) {
            throw new IllegalArgumentException("Detector response must contain a boolean failure flag");
        }
        if (reason != null && !reason.isMissingNode() && !reason.isNull() && !reason.isTextual()) {
            throw new IllegalArgumentException("Detector response reason must be a string");
        }
        double confidence = score.doubleValue();
        return new SemanticVerdict(confidence, failure == null ? confidence > 0 : failure.booleanValue(),
                reason == null ? null : reason.textValue());
    }
}
