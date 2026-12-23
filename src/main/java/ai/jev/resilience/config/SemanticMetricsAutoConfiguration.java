// SPDX-License-Identifier: MIT

package ai.jev.resilience.config;

import ai.jev.resilience.metrics.MicrometerScreeningObserver;
import ai.jev.resilience.metrics.ScreeningObserver;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

/**
 * Publishes screening decisions to Micrometer when it is on the classpath and a
 * {@link MeterRegistry} bean exists. All Micrometer types stay in this configuration and
 * {@link MicrometerScreeningObserver}, so the core aspect loads without {@code micrometer-core}.
 */
@AutoConfiguration(
        before = SemanticResilienceAutoConfiguration.class,
        afterName = {
                "org.springframework.boot.actuate.autoconfigure.metrics.CompositeMeterRegistryAutoConfiguration",
                "org.springframework.boot.actuate.autoconfigure.metrics.export.simple.SimpleMetricsExportAutoConfiguration"
        })
@ConditionalOnClass(MeterRegistry.class)
public class SemanticMetricsAutoConfiguration {

    @Bean
    @ConditionalOnBean(MeterRegistry.class)
    @ConditionalOnMissingBean(ScreeningObserver.class)
    ScreeningObserver micrometerScreeningObserver(MeterRegistry registry) {
        return new MicrometerScreeningObserver(registry);
    }
}
