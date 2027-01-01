// SPDX-License-Identifier: MIT

package ai.jev.resilience;

import ai.jev.resilience.annotation.SemanticCircuitBreaker;
import ai.jev.resilience.aop.ReactiveSemanticCircuitBreakerAspect;
import ai.jev.resilience.config.BuiltInSemanticProvidersAutoConfiguration;
import ai.jev.resilience.config.SemanticMetricsAutoConfiguration;
import ai.jev.resilience.config.SemanticResilienceAutoConfiguration;
import ai.jev.resilience.config.SemanticResilienceProperties;
import ai.jev.resilience.detector.InactiveDetector;
import ai.jev.resilience.detector.SemanticFailureDetector;
import ai.jev.resilience.detector.SemanticVerdict;
import ai.jev.resilience.exception.SemanticEvaluationException;
import ai.jev.resilience.exception.SemanticFailureException;
import ai.jev.resilience.metrics.MicrometerScreeningObserver;
import ai.jev.resilience.metrics.ScreeningObserver;
import ai.jev.resilience.metrics.ScreeningOutcome;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.Signature;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.util.unit.DataSize;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.lang.annotation.Annotation;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Screening decision metrics (#37). All payloads are synthetic. */
class ScreeningMetricsTest {
    private static final Duration TIMEOUT = Duration.ofMillis(200);
    private static final String METRIC = MicrometerScreeningObserver.METRIC_NAME;

    private final SemanticResilienceProperties properties = new SemanticResilienceProperties();
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final ScreeningObserver observer = new MicrometerScreeningObserver(registry);

    @Test
    void countsEachOutcomeOnce() throws Throwable {
        StepVerifier.create(screen(Mono.just("ok"), scored(0.10), 0.85)).expectNext("ok").verifyComplete();
        StepVerifier.create(screen(Mono.just("bad"), scored(0.95), 0.85))
                .verifyError(SemanticFailureException.class);
        StepVerifier.create(screen(Mono.just("down"), (body, context) -> Mono.error(new IllegalStateException()),
                0.85)).expectNext("down").verifyComplete();

        assertThat(count(ScreeningOutcome.PASSED)).isEqualTo(1);
        assertThat(count(ScreeningOutcome.MATCHED)).isEqualTo(1);
        assertThat(count(ScreeningOutcome.ERROR)).isEqualTo(1);
        assertThat(count(ScreeningOutcome.SKIPPED_OVERSIZE)).isZero();
        assertThat(count(ScreeningOutcome.INACTIVE)).isZero();
    }

    @Test
    void aValidZeroScoreCountsAsPassedNotInactive() throws Throwable {
        StepVerifier.create(screen(Mono.just("clean"), scored(0), 0.85)).expectNext("clean").verifyComplete();

        assertThat(count(ScreeningOutcome.PASSED)).isEqualTo(1);
        assertThat(count(ScreeningOutcome.INACTIVE)).isZero();
    }

    @Test
    void theNoKeyFallbackCountsAsInactive() throws Throwable {
        StepVerifier.create(screen(Flux.just("a", "b"), InactiveDetector.INSTANCE, 0.85))
                .expectNext("a", "b").verifyComplete();

        assertThat(count(ScreeningOutcome.INACTIVE)).isEqualTo(2);
        assertThat(count(ScreeningOutcome.PASSED)).isZero();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aTimeoutCountsOnceAsAnErrorUnderEitherFailurePolicy(boolean failOpen) throws Throwable {
        properties.setFailOpen(failOpen);
        SemanticFailureDetector slow = (body, context) -> Mono.never();

        if (failOpen) {
            StepVerifier.create(screen(Mono.just("slow"), slow, 0.85)).expectNext("slow").verifyComplete();
        } else {
            StepVerifier.create(screen(Mono.just("slow"), slow, 0.85))
                    .verifyError(SemanticEvaluationException.class);
        }

        assertThat(count(ScreeningOutcome.ERROR)).isEqualTo(1);
        assertThat(totalCount()).isEqualTo(1);
    }

    @Test
    void anOversizedItemCountsAsSkipped() throws Throwable {
        properties.setMaxPayloadSize(DataSize.ofBytes(2));

        StepVerifier.create(screen(Mono.just("too large"), scored(0.10), 0.85))
                .expectNext("too large").verifyComplete();

        assertThat(count(ScreeningOutcome.SKIPPED_OVERSIZE)).isEqualTo(1);
        assertThat(totalCount()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void anItemJacksonCannotSerializeCountsOnceAsAnError(boolean failOpen) throws Throwable {
        properties.setFailOpen(failOpen);
        var unserializable = new FailingGetter();
        List<String> evaluated = new ArrayList<>();
        SemanticFailureDetector recording = (body, context) -> {
            evaluated.add(body);
            return Mono.just(SemanticVerdict.fromScore(0.10));
        };

        if (failOpen) {
            StepVerifier.create(screen(Mono.just(unserializable), recording, 0.85))
                    .expectNext(unserializable).verifyComplete();
        } else {
            StepVerifier.create(screen(Mono.just(unserializable), recording, 0.85))
                    .verifyError(SemanticEvaluationException.class);
        }

        assertThat(evaluated).isEmpty();
        assertThat(count(ScreeningOutcome.ERROR)).isEqualTo(1);
        assertThat(totalCount()).isEqualTo(1);
    }

    /** Jackson fails on this synthetic DTO because its only getter throws. */
    public static class FailingGetter {
        public String getStatus() {
            throw new IllegalStateException("synthetic getter failure");
        }
    }

    @Test
    void emptyPublishersAndUpstreamErrorsRecordNothing() throws Throwable {
        StepVerifier.create(screen(Mono.empty(), scored(0.10), 0.85)).verifyComplete();
        StepVerifier.create(screen(Mono.error(new IllegalStateException("upstream")), scored(0.10), 0.85))
                .verifyError(IllegalStateException.class);
        StepVerifier.create(screen(Flux.error(new IllegalStateException("upstream")), scored(0.10), 0.85))
                .verifyError(IllegalStateException.class);

        assertThat(totalCount()).isZero();
    }

    @Test
    void durationCoversTheDetectorButNotTimeSpentDownstream() throws Throwable {
        AtomicBoolean recordedBeforeDelivery = new AtomicBoolean();
        List<Long> durations = new ArrayList<>();
        ScreeningObserver capturing = (outcome, nanos) -> durations.add(nanos);
        SemanticFailureDetector delayed = (body, context) ->
                Mono.delay(Duration.ofMillis(50)).map(tick -> SemanticVerdict.fromScore(0.10));

        Flux<String> screened = screen(Flux.just("first"), delayed, 0.85, capturing);
        StepVerifier.create(screened
                        .doOnNext(item -> recordedBeforeDelivery.set(durations.size() == 1))
                        // Slow downstream work after the decision must not be counted.
                        .concatMap(item -> Mono.delay(Duration.ofMillis(300)).thenReturn(item)))
                .expectNext("first").verifyComplete();

        assertThat(recordedBeforeDelivery).isTrue();
        assertThat(durations).hasSize(1);
        // Ordering (recorded before delivery) is what excludes downstream time; only a lower bound here,
        // so a slow CI machine cannot make the test flaky.
        assertThat(durations.get(0)).isGreaterThanOrEqualTo(TimeUnit.MILLISECONDS.toNanos(40));
    }

    @Test
    void aThrowingObserverLeavesResultsAndExceptionsIntact() throws Throwable {
        ScreeningObserver broken = (outcome, nanos) -> {
            throw new IllegalStateException("registry down");
        };

        StepVerifier.create(screen(Flux.just("a", "b"), scored(0.10), 0.85, broken))
                .expectNext("a", "b").verifyComplete();
        StepVerifier.create(screen(Mono.just("bad"), scored(0.95), 0.85, broken))
                .verifyError(SemanticFailureException.class);
        properties.setFailOpen(false);
        StepVerifier.create(screen(Mono.just("down"), (body, context) -> Mono.error(new IllegalStateException()),
                0.85, broken)).verifyError(SemanticEvaluationException.class);
    }

    @Test
    void onlyTheFixedOutcomeTagIsRecorded() throws Throwable {
        StepVerifier.create(screen(Mono.just("{\"card\":\"4111111111111111\"}"), scored(0.95), 0.85))
                .verifyError(SemanticFailureException.class);

        Timer timer = registry.get(METRIC).tag("outcome", "matched").timer();
        assertThat(timer.getId().getTags()).extracting(tag -> tag.getKey()).containsExactly("outcome");
        assertThat(registry.getMeters()).allSatisfy(meter -> assertThat(meter.getId().getTags())
                .allSatisfy(tag -> assertThat(tag.getValue())
                        .isIn("passed", "matched", "error", "skipped_oversize", "skipped_saturated", "inactive")));
    }

    // ---------------------------------------------------------------- Spring wiring

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class,
                    BuiltInSemanticProvidersAutoConfiguration.class, SemanticResilienceAutoConfiguration.class,
                    SemanticMetricsAutoConfiguration.class))
            .withPropertyValues("resilience.semantic.provider=mock");

    @Test
    void publishesToTheMeterRegistryWhenOneExists() {
        runner.withUserConfiguration(RegistryConfiguration.class).run(context -> {
            assertThat(context).hasSingleBean(ScreeningObserver.class);
            assertThat(context.getBean(ScreeningObserver.class)).isInstanceOf(MicrometerScreeningObserver.class);
            assertThat(context.getBean(MeterRegistry.class).find(METRIC).timers()).hasSize(6);
        });
    }

    @Test
    void startsWithoutARegistry() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(ReactiveSemanticCircuitBreakerAspect.class);
            assertThat(context).doesNotHaveBean(ScreeningObserver.class);
        });
    }

    @Test
    void startsWithoutMicrometerOnTheClasspath() {
        runner.withClassLoader(new FilteredClassLoader(MeterRegistry.class))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(ReactiveSemanticCircuitBreakerAspect.class);
                    assertThat(context).doesNotHaveBean(ScreeningObserver.class);
                });
    }

    @Test
    void twoRegistriesWithoutAPrimaryBackOffAndScreeningStillWorks() {
        runner.withUserConfiguration(TwoRegistriesConfiguration.class).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(ScreeningObserver.class);
            assertScreensNormally(context.getBean(ReactiveSemanticCircuitBreakerAspect.class));
            for (MeterRegistry each : context.getBeansOfType(MeterRegistry.class).values()) {
                assertThat(each.find(METRIC).timers()).isEmpty();
            }
        });
    }

    @Test
    void aPrimaryRegistryIsUsedWhenThereAreSeveral() {
        runner.withUserConfiguration(PrimaryRegistryConfiguration.class).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(ScreeningObserver.class)).isInstanceOf(MicrometerScreeningObserver.class);
            assertThat(context.getBean("primaryRegistry", MeterRegistry.class).find(METRIC).timers()).hasSize(6);
            assertThat(context.getBean("otherRegistry", MeterRegistry.class).find(METRIC).timers()).isEmpty();
        });
    }

    @Test
    void aConflictingMeterDisablesMetricsInsteadOfFailingStartup() {
        runner.withUserConfiguration(ConflictingMeterConfiguration.class).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(ScreeningObserver.class)).isSameAs(ScreeningObserver.NOOP);
            assertScreensNormally(context.getBean(ReactiveSemanticCircuitBreakerAspect.class));
        });
    }

    @Test
    void jevWithoutAnApiKeyUsesTheInactiveDetector() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class,
                        BuiltInSemanticProvidersAutoConfiguration.class, SemanticResilienceAutoConfiguration.class,
                        SemanticMetricsAutoConfiguration.class))
                .withUserConfiguration(RegistryConfiguration.class)
                .withPropertyValues("resilience.semantic.provider=jev")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    var aspect = context.getBean(ReactiveSemanticCircuitBreakerAspect.class);
                    Mono<Object> screened = ((Mono<?>) intercept(aspect, Mono.just("payment"), 0.85)).cast(Object.class);
                    StepVerifier.create(screened).expectNext("payment").verifyComplete();
                    assertThat(context.getBean(MeterRegistry.class).get(METRIC).tag("outcome", "inactive")
                            .timer().count()).isEqualTo(1);
                });
    }

    @Configuration(proxyBeanMethods = false)
    static class RegistryConfiguration {
        @Bean
        MeterRegistry meterRegistry() {
            return new SimpleMeterRegistry();
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class TwoRegistriesConfiguration {
        @Bean
        MeterRegistry firstRegistry() {
            return new SimpleMeterRegistry();
        }

        @Bean
        MeterRegistry secondRegistry() {
            return new SimpleMeterRegistry();
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class PrimaryRegistryConfiguration {
        @Bean
        @Primary
        MeterRegistry primaryRegistry() {
            return new SimpleMeterRegistry();
        }

        @Bean
        MeterRegistry otherRegistry() {
            return new SimpleMeterRegistry();
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class ConflictingMeterConfiguration {
        @Bean
        MeterRegistry meterRegistry() {
            SimpleMeterRegistry registry = new SimpleMeterRegistry();
            // A counter with the same name and tags makes registering the timer throw.
            registry.counter(METRIC, "outcome", "passed");
            return registry;
        }
    }

    /** The aspect still screens: with the mock provider (score 0) an item passes through unchanged. */
    private static void assertScreensNormally(ReactiveSemanticCircuitBreakerAspect aspect) throws Throwable {
        // The runner uses the mock provider with score 0, so every item passes.
        Mono<Object> passed = ((Mono<?>) intercept(aspect, Mono.just("payment"), 0.85)).cast(Object.class);
        StepVerifier.create(passed).expectNext("payment").verifyComplete();
    }

    // ---------------------------------------------------------------- helpers

    private long count(ScreeningOutcome outcome) {
        return registry.get(METRIC).tag("outcome", outcome.tagValue()).timer().count();
    }

    private long totalCount() {
        return registry.find(METRIC).timers().stream().mapToLong(Timer::count).sum();
    }

    private SemanticFailureDetector scored(double score) {
        return (body, context) -> Mono.just(SemanticVerdict.fromScore(score));
    }

    @SuppressWarnings("unchecked")
    private <P> P screen(P input, SemanticFailureDetector detector, double threshold) throws Throwable {
        return screen(input, detector, threshold, observer);
    }

    @SuppressWarnings("unchecked")
    private <P> P screen(P input, SemanticFailureDetector detector, double threshold, ScreeningObserver observer)
            throws Throwable {
        var aspect = new ReactiveSemanticCircuitBreakerAspect(detector, new ObjectMapper(), properties, TIMEOUT,
                observer);
        return (P) intercept(aspect, input, threshold);
    }

    private static Object intercept(ReactiveSemanticCircuitBreakerAspect aspect, Object input, double threshold)
            throws Throwable {
        ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
        Signature signature = mock(Signature.class);
        when(signature.toLongString()).thenReturn("PaymentService.fetchStatus()");
        when(joinPoint.getSignature()).thenReturn(signature);
        when(joinPoint.proceed()).thenReturn(input);
        return aspect.around(joinPoint, new SemanticCircuitBreaker() {
            @Override
            public double confidenceThreshold() {
                return threshold;
            }

            @Override
            public Class<? extends Annotation> annotationType() {
                return SemanticCircuitBreaker.class;
            }
        });
    }
}
