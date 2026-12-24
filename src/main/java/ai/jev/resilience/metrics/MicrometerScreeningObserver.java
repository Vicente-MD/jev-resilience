// SPDX-License-Identifier: MIT

package ai.jev.resilience.metrics;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Records screening decisions as one Micrometer {@link Timer}, {@value #METRIC_NAME}, tagged
 * {@code outcome}. A timer gives both the count and the duration of decisions.
 * Only loaded by {@code SemanticMetricsAutoConfiguration} when Micrometer is on the classpath.
 */
public final class MicrometerScreeningObserver implements ScreeningObserver {

    public static final String METRIC_NAME = "jev.resilience.screening.decisions";

    private final Map<ScreeningOutcome, Timer> timers = new EnumMap<>(ScreeningOutcome.class);

    public MicrometerScreeningObserver(MeterRegistry registry) {
        for (ScreeningOutcome outcome : ScreeningOutcome.values()) {
            timers.put(outcome, Timer.builder(METRIC_NAME)
                    .description("Semantic screening decisions for @SemanticCircuitBreaker methods")
                    .tag("outcome", outcome.tagValue())
                    .register(registry));
        }
    }

    @Override
    public void record(ScreeningOutcome outcome, long durationNanos) {
        timers.get(outcome).record(durationNanos, TimeUnit.NANOSECONDS);
    }
}
