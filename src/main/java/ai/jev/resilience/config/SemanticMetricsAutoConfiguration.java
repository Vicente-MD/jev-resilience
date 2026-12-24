// SPDX-License-Identifier: MIT

package ai.jev.resilience.config;

import ai.jev.resilience.metrics.MicrometerScreeningObserver;
import ai.jev.resilience.metrics.ScreeningObserver;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnSingleCandidate;
import org.springframework.context.annotation.Bean;

/**
 * Publishes screening decisions to Micrometer when it is on the classpath and there is a single
 * (or primary) {@link MeterRegistry}. With several registries and no primary, metrics back off.
 * All Micrometer types stay in this configuration and {@link MicrometerScreeningObserver}, so the
 * core aspect loads without {@code micrometer-core}. If the meters cannot be registered, screening
 * continues without metrics.
 */
@AutoConfiguration(
        before = SemanticResilienceAutoConfiguration.class,
        afterName = {
                "org.springframework.boot.actuate.autoconfigure.metrics.CompositeMeterRegistryAutoConfiguration",
                "org.springframework.boot.actuate.autoconfigure.metrics.export.simple.SimpleMetricsExportAutoConfiguration"
        })
@ConditionalOnClass(MeterRegistry.class)
public class SemanticMetricsAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(SemanticMetricsAutoConfiguration.class);

    @Bean
    @ConditionalOnSingleCandidate(MeterRegistry.class)
    @ConditionalOnMissingBean(ScreeningObserver.class)
    ScreeningObserver micrometerScreeningObserver(MeterRegistry registry) {
        try {
            return new MicrometerScreeningObserver(registry);
        } catch (RuntimeException e) {
            // Only the exception type: never let a metrics conflict stop the application or leak details.
            log.warn("Screening metrics disabled: could not register {} ({}); screening continues without metrics",
                    MicrometerScreeningObserver.METRIC_NAME, e.getClass().getSimpleName());
            return ScreeningObserver.NOOP;
        }
    }
}
