// SPDX-License-Identifier: MIT

package ai.jev.resilience.metrics;

/**
 * What happened to one emitted item. These are the only values of the {@code outcome} tag, so the
 * number of time series stays fixed and nothing about the payload is recorded.
 */
public enum ScreeningOutcome {
    /** Screened, and the verdict was negative or below the threshold. A valid score of zero counts here. */
    PASSED("passed"),
    /** Screened, and the verdict was a failure above the threshold. */
    MATCHED("matched"),
    /** The detector failed, timed out or returned no verdict, under either failure policy. */
    ERROR("error"),
    /** Not sent to the detector because the item is larger than {@code max-payload-size}. */
    SKIPPED_OVERSIZE("skipped_oversize"),
    /** The item passed through unscreened because every detector permit was in use. */
    SKIPPED_SATURATED("skipped_saturated"),
    /** Screening is not active (Jev without an API key), so the item passed through unscreened. */
    INACTIVE("inactive");

    private final String tagValue;

    ScreeningOutcome(String tagValue) {
        this.tagValue = tagValue;
    }

    /** The value of the {@code outcome} tag. */
    public String tagValue() {
        return tagValue;
    }
}
