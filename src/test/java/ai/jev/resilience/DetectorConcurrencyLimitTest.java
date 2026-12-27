// SPDX-License-Identifier: MIT
package ai.jev.resilience;

import ai.jev.resilience.annotation.SemanticCircuitBreaker;
import ai.jev.resilience.aop.ReactiveSemanticCircuitBreakerAspect;
import ai.jev.resilience.config.SemanticResilienceProperties;
import ai.jev.resilience.detector.SemanticFailureDetector;
import ai.jev.resilience.detector.SemanticVerdict;
import ai.jev.resilience.metrics.ScreeningOutcome;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.Signature;
import org.junit.jupiter.api.Test;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.test.StepVerifier;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DetectorConcurrencyLimitTest {
    private final List<ScreeningOutcome> outcomes = new CopyOnWriteArrayList<>();

    @Test
    void saturatedItemPassesThroughWithoutCallingDetector() throws Throwable {
        Sinks.One<SemanticVerdict> first = Sinks.one();
        AtomicInteger calls = new AtomicInteger();
        ReactiveSemanticCircuitBreakerAspect aspect = aspect((payload, context) ->
                calls.incrementAndGet() == 1 ? first.asMono() : Mono.just(passed()), true);
        Disposable pending = mono(aspect, "first").subscribe();
        StepVerifier.create(mono(aspect, "second")).expectNext("second").verifyComplete();
        assertThat(calls).hasValue(1);
        assertThat(outcomes).containsExactly(ScreeningOutcome.SKIPPED_SATURATED);
        first.tryEmitValue(passed());
        pending.dispose();
        StepVerifier.create(mono(aspect, "third")).expectNext("third").verifyComplete();
        assertThat(calls).hasValue(2);
    }

    @Test
    void cancellationReleasesPermit() throws Throwable {
        AtomicInteger calls = new AtomicInteger();
        ReactiveSemanticCircuitBreakerAspect aspect = aspect((payload, context) ->
                calls.incrementAndGet() == 1 ? Mono.never() : Mono.just(passed()), true);
        Disposable pending = mono(aspect, "first").subscribe();
        pending.dispose();
        StepVerifier.create(mono(aspect, "second")).expectNext("second").verifyComplete();
        assertThat(calls).hasValue(2);
        assertThat(outcomes).containsExactly(ScreeningOutcome.PASSED);
    }

    @Test
    void permitIsReleasedBeforeVerdictReachesDownstream() throws Throwable {
        AtomicInteger calls = new AtomicInteger();
        ReactiveSemanticCircuitBreakerAspect aspect = aspect((payload, context) -> {
            calls.incrementAndGet();
            return Mono.just(passed());
        }, true);
        StepVerifier.create(mono(aspect, "first").flatMap(value -> monoUnchecked(aspect, "second")))
                .expectNext("second").verifyComplete();
        assertThat(calls).hasValue(2);
        assertThat(outcomes).containsExactly(ScreeningOutcome.PASSED, ScreeningOutcome.PASSED);
    }

    @Test
    void errorAndTimeoutReleasePermit() throws Throwable {
        AtomicInteger calls = new AtomicInteger();
        ReactiveSemanticCircuitBreakerAspect aspect = aspect((payload, context) -> {
            int call = calls.incrementAndGet();
            if (call == 1) return Mono.error(new IllegalStateException("down"));
            if (call == 2) return Mono.never();
            return Mono.just(passed());
        }, true, Duration.ofMillis(20));
        StepVerifier.create(mono(aspect, "error")).expectNext("error").verifyComplete();
        StepVerifier.create(mono(aspect, "timeout")).expectNext("timeout").verifyComplete();
        StepVerifier.create(mono(aspect, "after")).expectNext("after").verifyComplete();
        assertThat(calls).hasValue(3);
    }

    @Test
    void synchronousFluxItemsAreBothScreenedWithLimitOne() throws Throwable {
        AtomicInteger calls = new AtomicInteger();
        ReactiveSemanticCircuitBreakerAspect aspect = aspect((payload, context) -> {
            calls.incrementAndGet();
            return Mono.just(passed());
        }, true);
        StepVerifier.create(flux(aspect)).expectNext("one", "two").verifyComplete();
        assertThat(calls).hasValue(2);
    }

    @Test
    void negativeLimitIsRejected() {
        SemanticResilienceProperties properties = new SemanticResilienceProperties();
        properties.setMaxConcurrentDetectorCalls(-1);
        assertThatThrownBy(() -> new ReactiveSemanticCircuitBreakerAspect(
                (payload, context) -> Mono.just(passed()), new ObjectMapper(), properties,
                Duration.ofSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("max-concurrent-detector-calls");
    }

    private ReactiveSemanticCircuitBreakerAspect aspect(SemanticFailureDetector detector, boolean failOpen) {
        return aspect(detector, failOpen, Duration.ofSeconds(5));
    }

    private ReactiveSemanticCircuitBreakerAspect aspect(SemanticFailureDetector detector, boolean failOpen,
                                                        Duration timeout) {
        SemanticResilienceProperties properties = new SemanticResilienceProperties();
        properties.setMaxConcurrentDetectorCalls(1);
        properties.setFailOpen(failOpen);
        return new ReactiveSemanticCircuitBreakerAspect(detector, new ObjectMapper(), properties,
                timeout, (outcome, duration) -> outcomes.add(outcome));
    }

    private SemanticVerdict passed() {
        return new SemanticVerdict(0.1, false, "ok");
    }

    @SuppressWarnings("unchecked")
    private Mono<String> mono(ReactiveSemanticCircuitBreakerAspect aspect, String value) throws Throwable {
        return (Mono<String>) aspect.around(joinPoint(Mono.just(value)), annotation());
    }

    private Mono<String> monoUnchecked(ReactiveSemanticCircuitBreakerAspect aspect, String value) {
        try {
            return mono(aspect, value);
        } catch (Throwable error) {
            return Mono.error(error);
        }
    }

    @SuppressWarnings("unchecked")
    private Flux<String> flux(ReactiveSemanticCircuitBreakerAspect aspect) throws Throwable {
        return (Flux<String>) aspect.around(joinPoint(Flux.just("one", "two")), annotation());
    }

    private ProceedingJoinPoint joinPoint(Object result) throws Throwable {
        ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
        Signature signature = mock(Signature.class);
        when(signature.toLongString()).thenReturn("test");
        when(joinPoint.getSignature()).thenReturn(signature);
        when(joinPoint.proceed()).thenReturn(result);
        return joinPoint;
    }

    private SemanticCircuitBreaker annotation() {
        SemanticCircuitBreaker annotation = mock(SemanticCircuitBreaker.class);
        when(annotation.confidenceThreshold()).thenReturn(SemanticCircuitBreaker.INHERIT_THRESHOLD);
        return annotation;
    }
}
