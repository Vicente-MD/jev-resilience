// SPDX-License-Identifier: MIT

package ai.jev.resilience.config;

import ai.jev.resilience.aop.ReactiveSemanticCircuitBreakerAspect;
import ai.jev.resilience.detector.SemanticFailureDetector;
import ai.jev.resilience.metrics.ScreeningObserver;
import ai.jev.resilience.spi.SemanticDetectorProvider;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.EnableAspectJAutoProxy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Selects a provider and configures reactive interception. */
@AutoConfiguration
@EnableAspectJAutoProxy
@EnableConfigurationProperties(SemanticResilienceProperties.class)
public class SemanticResilienceAutoConfiguration {
    private static final Logger log = LoggerFactory.getLogger(SemanticResilienceAutoConfiguration.class);

    @Bean
    @ConditionalOnMissingBean
    ReactiveSemanticCircuitBreakerAspect reactiveSemanticCircuitBreakerAspect(
            List<SemanticDetectorProvider> providers, SemanticResilienceProperties properties, ObjectMapper mapper,
            ObjectProvider<ScreeningObserver> observers) {
        Map<String, SemanticDetectorProvider> byId = new HashMap<>();
        for (SemanticDetectorProvider provider : providers) {
            if (byId.putIfAbsent(provider.id(), provider) != null) {
                throw new IllegalStateException("Duplicate semantic detector provider: " + provider.id());
            }
        }
        SemanticDetectorProvider provider = byId.get(properties.getProvider());
        if (provider == null) {
            throw new IllegalStateException("Unknown semantic detector provider: " + properties.getProvider()
                    + ". Available providers: " + byId.keySet());
        }
        Duration timeout = properties.getTimeout() == null ? provider.defaultTimeout() : properties.getTimeout();
        if (timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("resilience.semantic.timeout must be positive");
        }
        double threshold = properties.getThreshold();
        if (!Double.isFinite(threshold) || threshold < 0 || threshold > 1) {
            throw new IllegalArgumentException("resilience.semantic.threshold must be between 0 and 1");
        }
        if (threshold == 1.0) {
            log.warn("resilience.semantic.threshold is 1.0, so methods inheriting this value can never match: "
                    + "scores cannot exceed 1.0 and the comparison is strict. Evaluations still run. "
                    + "Lower the threshold, or set a lower threshold on the annotation.");
        }
        if (properties.getMaxPayloadSize().isNegative()) {
            throw new IllegalArgumentException("resilience.semantic.max-payload-size must be zero or positive");
        }
        if (properties.isObserveOnly() && !properties.isFailOpen()) {
            throw new IllegalArgumentException("resilience.semantic.observe-only cannot be combined with "
                    + "resilience.semantic.fail-open=false");
        }
        SemanticFailureDetector detector = provider.create();
        if (detector == null) {
            // A provider that returns null would otherwise pass an unusable detector into the aspect;
            // with fail-open enabled every response would then go through unscreened. Fail the startup
            // right here, naming the selected provider id and the null factory result. Do not log the
            // provider object or its settings.
            throw new IllegalStateException("Semantic detector provider '" + provider.id()
                    + "' returned null from create(); the provider factory must return a "
                    + "SemanticFailureDetector, not null");
        }
        return new ReactiveSemanticCircuitBreakerAspect(detector, mapper, properties, timeout,
                observers.getIfAvailable(() -> ScreeningObserver.NOOP));
    }
}
