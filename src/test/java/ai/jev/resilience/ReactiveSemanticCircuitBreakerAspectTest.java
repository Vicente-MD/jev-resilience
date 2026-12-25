// SPDX-License-Identifier: MIT

package ai.jev.resilience;

import ai.jev.resilience.annotation.SemanticCircuitBreaker;
import ai.jev.resilience.aop.ReactiveSemanticCircuitBreakerAspect;
import ai.jev.resilience.config.SemanticResilienceProperties;
import ai.jev.resilience.detector.SemanticFailureDetector;
import ai.jev.resilience.detector.SemanticVerdict;
import ai.jev.resilience.exception.SemanticEvaluationException;
import ai.jev.resilience.exception.SemanticFailureException;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.reactor.circuitbreaker.operator.CircuitBreakerOperator;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.Signature;
import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.lang.annotation.Annotation;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ReactiveSemanticCircuitBreakerAspectTest {
    private static final Duration TIMEOUT = Duration.ofMillis(750);
    private static final String IGNORED_MARKER = "synthetic-ignored-customer-field";
    private static final String GETTER_ERROR = "synthetic status lookup failure";
    private final SemanticResilienceProperties properties = new SemanticResilienceProperties();

    @Test
    void usesStrictThresholdAndRequiresAPositiveClassification() throws Throwable {
        StepVerifier.create(screen(Mono.just("equal"), scored(0.85), 0.85))
                .expectNext("equal").verifyComplete();
        StepVerifier.create(screen(Mono.just("above"), scored(0.86), 0.85))
                .expectErrorSatisfies(error -> assertThat(error).isInstanceOfSatisfying(
                        SemanticFailureException.class, failure -> {
                            assertThat(failure.getConfidenceScore()).isEqualTo(0.86);
                            assertThat(failure.getPayloadSnippet()).isNull();
                        })).verify();
        StepVerifier.create(screen(Mono.just("healthy"),
                        (body, context) -> Mono.just(new SemanticVerdict(0.98, false, null)), 0.85))
                .expectNext("healthy").verifyComplete();
    }

    @Test
    void usesGlobalThresholdUnlessAnnotationOverridesIt() throws Throwable {
        properties.setThreshold(0.40);
        StepVerifier.create(screen(Mono.just("classified"), scored(0.60), SemanticCircuitBreaker.INHERIT_THRESHOLD))
                .verifyError(SemanticFailureException.class);
        StepVerifier.create(screen(Mono.just("allowed"), scored(0.60), 0.70))
                .expectNext("allowed").verifyComplete();
    }

    @Test
    void screensEachFluxItemAndPreservesUpstreamErrors() throws Throwable {
        RuntimeException downstreamError = new RuntimeException("downstream failed");
        Flux<?> result = (Flux<?>) intercept(Flux.just("good", Map.of("status", "ok"))
                .concatWith(Mono.error(downstreamError)), (body, context) -> {
            assertThat(context.operation()).isEqualTo("PaymentService.fetchStatus()");
            assertThat(body).isIn("good", "{\"status\":\"ok\"}");
            return Mono.just(SemanticVerdict.fromScore(0.1));
        }, 0.85);
        StepVerifier.create(result)
                .assertNext(item -> assertThat(item).isEqualTo("good"))
                .assertNext(item -> assertThat(item).isEqualTo(Map.of("status", "ok")))
                .expectErrorSatisfies(error -> assertThat(error).isSameAs(downstreamError)).verify();
    }

    @Test
    void skipsDetectorForEmptyMono() throws Throwable {
        SemanticFailureDetector detector = mock(SemanticFailureDetector.class);

        StepVerifier.create(screen(Mono.empty(), detector, 0.85)).verifyComplete();
        verifyNoInteractions(detector);
    }

    @Test
    void skipsDetectorForEmptyFlux() throws Throwable {
        SemanticFailureDetector detector = mock(SemanticFailureDetector.class);

        Flux<?> result = (Flux<?>) intercept(Flux.empty(), detector, 0.85);
        StepVerifier.create(result).verifyComplete();
        verifyNoInteractions(detector);
    }

    @Test
    void failsOpenOnAsynchronousErrorSynchronousErrorAndEmptyVerdict() throws Throwable {
        StepVerifier.create(screen(Mono.just("keep"), (body, context) -> Mono.error(new IllegalStateException()), 0.85))
                .expectNext("keep").verifyComplete();
        StepVerifier.create(screen(Mono.just("keep"), (body, context) -> {
                    throw new IllegalStateException();
                }, 0.85))
                .expectNext("keep").verifyComplete();
        StepVerifier.create(screen(Mono.just("keep"), (body, context) -> Mono.empty(), 0.85))
                .expectNext("keep").verifyComplete();
    }

    @Test
    void providerTimeoutDoesNotCountAsFailureButAConfirmedVerdictDoes() throws Throwable {
        CircuitBreaker breaker = CircuitBreaker.ofDefaults("payments");
        AtomicBoolean invoked = new AtomicBoolean();
        AtomicBoolean cancelled = new AtomicBoolean();
        Mono<String> screened = screen(Mono.just("keep"), (body, context) -> {
            invoked.set(true);
            return Mono.<SemanticVerdict>never().doOnCancel(() -> cancelled.set(true));
        }, 0.85);
        assertThat(invoked).isFalse();
        StepVerifier.withVirtualTime(() -> screened.transformDeferred(CircuitBreakerOperator.of(breaker)))
                .expectSubscription()
                .expectNoEvent(TIMEOUT.minusMillis(1))
                .thenAwait(Duration.ofMillis(1))
                .expectNext("keep").verifyComplete();
        assertThat(invoked).isTrue();
        assertThat(cancelled).isTrue();
        assertThat(breaker.getMetrics().getNumberOfFailedCalls()).isZero();

        StepVerifier.create(screen(Mono.just("failure"), scored(0.99), 0.85)
                        .transformDeferred(CircuitBreakerOperator.of(breaker)))
                .verifyError(SemanticFailureException.class);
        assertThat(breaker.getMetrics().getNumberOfFailedCalls()).isOne();
    }

    @Test
    void failOpenDetectorTimeoutCanOpenTheBreakerOnSlowCalls() throws Throwable {
        AtomicLong breakerTimestampNanos = new AtomicLong();
        CircuitBreaker breaker = CircuitBreaker.of("payments", CircuitBreakerConfig.custom()
                .slidingWindowSize(2)
                .minimumNumberOfCalls(2)
                .slowCallDurationThreshold(TIMEOUT.dividedBy(2))
                .slowCallRateThreshold(100)
                .currentTimestampFunction(clock -> breakerTimestampNanos.get(), TimeUnit.NANOSECONDS)
                .build());
        Mono<String> screened = screen(Mono.just("keep"), (body, context) -> Mono.never(), 0.85);

        for (int completedCalls = 1; completedCalls <= 2; completedCalls++) {
            assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
            StepVerifier.withVirtualTime(() -> screened.transformDeferred(CircuitBreakerOperator.of(breaker)))
                    .expectSubscription()
                    .expectNoEvent(TIMEOUT.minusMillis(1))
                    // Reactor's virtual time does not advance the breaker's clock.
                    .then(() -> breakerTimestampNanos.addAndGet(TIMEOUT.toNanos()))
                    .thenAwait(Duration.ofMillis(1))
                    .expectNext("keep").verifyComplete();

            assertThat(breaker.getMetrics().getNumberOfFailedCalls()).isZero();
            assertThat(breaker.getMetrics().getNumberOfSlowSuccessfulCalls()).isEqualTo(completedCalls);
        }
        assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);
    }

    @Test
    void failClosedReportsAnEvaluationErrorThatCanBeIgnoredByTheBreaker() throws Throwable {
        var providerError = new SemanticFailureException(0.99, "provider error");
        StepVerifier.create(screen(Mono.just("keep"), (body, context) -> Mono.error(providerError), 0.85))
                .expectNext("keep").verifyComplete();

        properties.setFailOpen(false);
        CircuitBreaker breaker = CircuitBreaker.of("payments", CircuitBreakerConfig.custom()
                .ignoreExceptions(SemanticEvaluationException.class).build());
        StepVerifier.create(screen(Mono.just("failure"), (body, context) -> Mono.error(providerError), 0.85)
                        .transformDeferred(CircuitBreakerOperator.of(breaker)))
                .expectErrorSatisfies(error -> assertThat(error).isExactlyInstanceOf(SemanticEvaluationException.class)
                        .hasNoCause().hasMessageContaining("SemanticFailureException"))
                .verify();
        assertThat(breaker.getMetrics().getNumberOfBufferedCalls()).isZero();
    }

    @Test
    void failOpenPassesThroughOneItemAndStillScreensTheNext() throws Throwable {
        var evaluated = new ArrayList<String>();
        Flux<?> screened = (Flux<?>) intercept(Flux.just("unknown", "maintenance", "later"), (body, context) -> {
            evaluated.add(body);
            if (body.equals("unknown")) {
                return Mono.error(new IllegalStateException("detector unavailable"));
            }
            return Mono.just(SemanticVerdict.fromScore(0.99));
        }, 0.85);

        StepVerifier.create(screened)
                .assertNext(item -> assertThat(item).isEqualTo("unknown"))
                .expectError(SemanticFailureException.class)
                .verify(Duration.ofSeconds(5));
        assertThat(evaluated).containsExactly("unknown", "maintenance");
    }

    @Test
    void failClosedFluxStopsAtFirstDetectorError() throws Throwable {
        properties.setFailOpen(false);
        var evaluated = new ArrayList<String>();
        Flux<?> screened = (Flux<?>) intercept(Flux.just("ok", "unknown", "later"), (body, context) -> {
            evaluated.add(body);
            if (body.equals("unknown")) {
                return Mono.error(new IllegalStateException("detector unavailable"));
            }
            return Mono.just(SemanticVerdict.fromScore(0.1));
        }, 0.85);

        StepVerifier.create(screened)
                .assertNext(item -> assertThat(item).isEqualTo("ok"))
                .expectError(SemanticEvaluationException.class)
                .verify(Duration.ofSeconds(5));
        assertThat(evaluated).containsExactly("ok", "unknown");
    }

    @Test
    void fluxCancellationStopsTheActiveEvaluationAndDoesNotStartTheNext() throws Throwable {
        AtomicInteger evaluations = new AtomicInteger();
        AtomicBoolean sourceCancelled = new AtomicBoolean();
        AtomicBoolean detectorCancelled = new AtomicBoolean();
        Flux<String> source = Flux.just("first", "second")
                .concatWith(Flux.never()).doOnCancel(() -> sourceCancelled.set(true));
        Flux<?> screened = (Flux<?>) intercept(source, (body, context) -> {
            assertThat(body).isEqualTo("first");
            evaluations.incrementAndGet();
            return Mono.<SemanticVerdict>never().doOnCancel(() -> detectorCancelled.set(true));
        }, 0.85);

        StepVerifier.create(screened)
                .then(() -> assertThat(evaluations).hasValue(1))
                .thenCancel()
                .verify(Duration.ofSeconds(5));
        assertThat(sourceCancelled).isTrue();
        assertThat(detectorCancelled).isTrue();
        assertThat(evaluations).hasValue(1);
    }

    @Test
    void payloadSizeLimitCountsUtf8BytesAndNeverCallsTheDetectorForOversizedItems() throws Throwable {
        properties.setMaxPayloadSize(DataSize.ofBytes(2));
        AtomicInteger evaluations = new AtomicInteger();
        SemanticFailureDetector detector = (body, context) -> {
            evaluations.incrementAndGet();
            return Mono.just(SemanticVerdict.fromScore(0));
        };

        StepVerifier.create(screen(Mono.just("é"), detector, 0.85)).expectNext("é").verifyComplete();
        StepVerifier.create(screen(Mono.just("€"), detector, 0.85)).expectNext("€").verifyComplete();
        properties.setFailOpen(false);
        StepVerifier.create(screen(Mono.just("€"), detector, 0.85))
                .expectErrorSatisfies(error -> assertThat(error).isExactlyInstanceOf(SemanticEvaluationException.class)
                        .hasMessageContaining("PayloadTooLargeException").hasNoCause())
                .verify();
        assertThat(evaluations).hasValue(1);

        properties.setMaxPayloadSize(DataSize.ofBytes(0));
        StepVerifier.create(screen(Mono.just("€"), detector, 0.85)).expectNext("€").verifyComplete();
        assertThat(evaluations).hasValue(2);
    }

    @Test
    void anItemJacksonCannotSerializeIsNeverScreenedThroughToString() throws Throwable {
        var evaluated = new ArrayList<String>();
        SemanticFailureDetector recording = (body, context) -> {
            evaluated.add(body);
            return Mono.just(SemanticVerdict.fromScore(0.99));
        };
        var unserializable = new UnserializablePayment();

        StepVerifier.create(screen(Mono.just(unserializable), recording, 0.85))
                .assertNext(item -> assertThat(item).isSameAs(unserializable))
                .verifyComplete();
        assertThat(evaluated).isEmpty();

        properties.setFailOpen(false);
        StepVerifier.create(screen(Mono.just(unserializable), recording, 0.85))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isExactlyInstanceOf(SemanticEvaluationException.class)
                        .hasNoCause()
                        .hasMessageNotContaining(IGNORED_MARKER)
                        .hasMessageNotContaining(GETTER_ERROR))
                .verify();
        assertThat(evaluated).isEmpty();

        // A DTO Jackson can serialize is still screened as JSON, and a raw string as it is.
        StepVerifier.create(screen(Mono.just(new SerializablePayment()), recording, 0.85))
                .verifyError(SemanticFailureException.class);
        StepVerifier.create(screen(Mono.just("raw status"), recording, 0.85))
                .verifyError(SemanticFailureException.class);
        assertThat(evaluated).containsExactly("{\"status\":\"settled\"}", "raw status");
    }

    /** Leaves a customer field out of JSON but keeps it in toString(), and fails while serializing. */
    public static class UnserializablePayment {
        @JsonIgnore
        public String getCustomerName() {
            return IGNORED_MARKER;
        }

        public String getStatus() {
            throw new IllegalStateException(GETTER_ERROR);
        }

        @Override
        public String toString() {
            return "UnserializablePayment[customerName=" + IGNORED_MARKER + "]";
        }
    }

    public static class SerializablePayment {
        public String getStatus() {
            return "settled";
        }
    }

    private SemanticFailureDetector scored(double score) {
        return (body, context) -> Mono.just(SemanticVerdict.fromScore(score));
    }

    @SuppressWarnings("unchecked")
    private <T> Mono<T> screen(Mono<T> input, SemanticFailureDetector detector, double threshold) throws Throwable {
        return (Mono<T>) intercept(input, detector, threshold);
    }

    private Object intercept(Object input, SemanticFailureDetector detector, double threshold) throws Throwable {
        var aspect = new ReactiveSemanticCircuitBreakerAspect(detector, new ObjectMapper(), properties, TIMEOUT);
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
