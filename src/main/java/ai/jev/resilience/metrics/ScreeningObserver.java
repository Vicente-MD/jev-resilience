// SPDX-License-Identifier: MIT

package ai.jev.resilience.metrics;

/**
 * Receives one call per screening decision. Implementations must not block. The aspect ignores
 * any exception an observer throws, so recording can never change an application result.
 */
@FunctionalInterface
public interface ScreeningObserver {

    /** Records nothing. Used when no observer is configured, for example without Micrometer. */
    ScreeningObserver NOOP = (outcome, durationNanos) -> { };

    /**
     * @param outcome what happened to the item
     * @param durationNanos time from the start of the item's screening to its decision, not
     *                      including any time spent downstream after the decision
     */
    void record(ScreeningOutcome outcome, long durationNanos);
}
