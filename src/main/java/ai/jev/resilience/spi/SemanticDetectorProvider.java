// SPDX-License-Identifier: MIT

package ai.jev.resilience.spi;

import ai.jev.resilience.detector.SemanticFailureDetector;

import java.time.Duration;

/**
 * Register an implementation as a Spring bean to add a selectable provider.
 * The starter calls only the selected provider's factory at application startup.
 */
public interface SemanticDetectorProvider {
    /** @return the unique configuration value used to select this provider */
    String id();

    /** @return the evaluation timeout when no application timeout is configured */
    default Duration defaultTimeout() {
        return Duration.ofMillis(750);
    }

    /** @return a detector configured by this provider */
    SemanticFailureDetector create();
}
