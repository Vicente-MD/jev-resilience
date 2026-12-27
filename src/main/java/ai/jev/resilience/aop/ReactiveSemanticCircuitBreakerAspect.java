// SPDX-License-Identifier: MIT

package ai.jev.resilience.aop;

import ai.jev.resilience.annotation.SemanticCircuitBreaker;
import ai.jev.resilience.config.SemanticResilienceProperties;
import ai.jev.resilience.detector.InactiveDetector;
import ai.jev.resilience.detector.SemanticContext;
import ai.jev.resilience.detector.SemanticFailureDetector;
import ai.jev.resilience.detector.SemanticVerdict;
import ai.jev.resilience.exception.SemanticEvaluationException;
import ai.jev.resilience.exception.SemanticFailureException;
import ai.jev.resilience.metrics.ScreeningObserver;
import ai.jev.resilience.metrics.ScreeningOutcome;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.SignalType;

import java.time.Duration;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Screens emitted values from annotated reactive methods. */
@Aspect
@Order(Ordered.LOWEST_PRECEDENCE)
public class ReactiveSemanticCircuitBreakerAspect {
    private static final Logger log = LoggerFactory.getLogger(ReactiveSemanticCircuitBreakerAspect.class);

    private static final long WARNING_INTERVAL_NANOS = Duration.ofMinutes(1).toNanos();

    private final AtomicLong lastWarning = new AtomicLong(System.nanoTime() - WARNING_INTERVAL_NANOS);
    private final SemanticFailureDetector detector;
    private final ObjectMapper objectMapper;
    private final SemanticResilienceProperties properties;
    private final Duration timeout;
    private final ScreeningObserver observer;
    private final boolean inactive;
    private final Semaphore detectorPermits;

    public ReactiveSemanticCircuitBreakerAspect(SemanticFailureDetector detector, ObjectMapper objectMapper,
                                               SemanticResilienceProperties properties, Duration timeout) {
        this(detector, objectMapper, properties, timeout, ScreeningObserver.NOOP);
    }

    /**
     * @param observer receives one call per screening decision; see {@link ScreeningOutcome}
     */
    public ReactiveSemanticCircuitBreakerAspect(SemanticFailureDetector detector, ObjectMapper objectMapper,
                                               SemanticResilienceProperties properties, Duration timeout,
                                               ScreeningObserver observer) {
        this.detector = detector;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.timeout = timeout;
        this.observer = observer == null ? ScreeningObserver.NOOP : observer;
        this.inactive = detector instanceof InactiveDetector;
        int limit = properties.getMaxConcurrentDetectorCalls();
        if (limit < 0) {
            throw new IllegalArgumentException(
                    "resilience.semantic.max-concurrent-detector-calls must not be negative");
        }
        this.detectorPermits = limit == 0 ? null : new Semaphore(limit);
    }

    @Around(value = "@annotation(annotation)", argNames = "joinPoint,annotation")
    public Object around(ProceedingJoinPoint joinPoint, SemanticCircuitBreaker annotation) throws Throwable {
        Object result = joinPoint.proceed();
        if (!(result instanceof Mono<?>) && !(result instanceof Flux<?>)) {
            log.warn("@SemanticCircuitBreaker requires Mono or Flux: {}", joinPoint.getSignature());
            return result;
        }

        double threshold = annotation.confidenceThreshold() == SemanticCircuitBreaker.INHERIT_THRESHOLD
                ? properties.getThreshold() : annotation.confidenceThreshold();
        if (!Double.isFinite(threshold) || threshold < 0 || threshold > 1) {
            throw new IllegalArgumentException("Semantic threshold must be between 0 and 1");
        }
        SemanticContext context = new SemanticContext(joinPoint.getSignature().toLongString());
        if (result instanceof Mono<?> mono) {
            return mono.flatMap(item -> screen(item, context, threshold));
        }
        // One evaluation at a time keeps items in order. Materializing makes an upstream error
        // wait its turn instead of discarding items that are still being screened.
        return ((Flux<?>) result).materialize().concatMap(signal -> {
            if (signal.isOnNext()) {
                return screen(signal.get(), context, threshold);
            }
            return signal.isOnError() ? Mono.error(signal.getThrowable()) : Mono.empty();
        });
    }

    private <T> Mono<T> screen(T item, SemanticContext context, double threshold) {
        // The clock starts when this item's screening starts and stops at its decision, before the item
        // or error is emitted, so time spent downstream is never counted.
        return Mono.defer(() -> {
            long start = System.nanoTime();
            return Mono.fromSupplier(() -> checkedPayload(item))
                    .flatMap(payload -> admittedEvaluation(payload, context))
                    .onErrorResume(error -> {
                        record(error instanceof PayloadTooLargeException
                                ? ScreeningOutcome.SKIPPED_OVERSIZE : ScreeningOutcome.ERROR, start);
                        if (!properties.isFailOpen()) {
                            return Mono.error(new SemanticEvaluationException(error));
                        }
                        logUnavailable(context, error);
                        return Mono.empty();
                    })
                    .flatMap(evaluation -> {
                        SemanticVerdict verdict = evaluation.verdict();
                if (verdict == null) {
                    record(ScreeningOutcome.SKIPPED_SATURATED, start);
                    return Mono.just(item);
                }
                        boolean matched = verdict.isFailure() && verdict.score() > threshold;
                        record(inactive ? ScreeningOutcome.INACTIVE
                                : matched ? ScreeningOutcome.MATCHED : ScreeningOutcome.PASSED, start);
                        if (matched && properties.isObserveOnly()) {
                            // Only the operation and score: the payload stays out of the log.
                            log.debug("Observe-only: {} would have been rejected (score {})",
                                    context.operation(), verdict.score());
                            return Mono.just(item);
                        }
                        if (matched) {
                            String retainedPayload = properties.isIncludePayloadInException() ? evaluation.payload() : null;
                            return Mono.<T>error(new SemanticFailureException(verdict.score(), retainedPayload));
                        }
                        return Mono.just(item);
                    })
                    .defaultIfEmpty(item);
        });
    }

    private Mono<Evaluation> admittedEvaluation(String payload, SemanticContext context) {
    return Mono.defer(() -> {
        if (inactive || detectorPermits == null) {
            return detectorEvaluation(payload, context);
        }
        if (!detectorPermits.tryAcquire()) {
            return Mono.just(new Evaluation(payload, null));
        }
        AtomicBoolean released = new AtomicBoolean();
        Runnable release = () -> {
            if (released.compareAndSet(false, true)) {
                detectorPermits.release();
            }
        };
        // Materializing releases the permit before the verdict or error is forwarded
        // downstream. Cancellation releases through doFinally instead.
        return detectorEvaluation(payload, context)
                .materialize()
                .map(signal -> {
                    release.run();
                    return signal;
                })
                .<Evaluation>dematerialize()
                .doFinally(signalType -> {
                    if (signalType == SignalType.CANCEL) {
                        release.run();
                    }
                });
    });
}

private Mono<Evaluation> detectorEvaluation(String payload, SemanticContext context) {
    return Mono.defer(() -> detector.evaluate(payload, context))
            .timeout(timeout)
            .switchIfEmpty(Mono.error(new IllegalStateException("Detector returned an empty verdict")))
            .map(verdict -> new Evaluation(payload, verdict));
}

    /** Never lets a metrics failure change the item, the exception or the order of emissions. */
    private void record(ScreeningOutcome outcome, long start) {
        try {
            observer.record(outcome, System.nanoTime() - start);
        } catch (RuntimeException e) {
            log.debug("Screening observer failed for outcome {}", outcome.tagValue(), e);
        }
    }

    /** Warns at most once a minute so an outage is visible without flooding the log. */
    private void logUnavailable(SemanticContext context, Throwable error) {
        // Only the type and status: messages can carry URLs or response content.
        String cause = SemanticEvaluationException.describeFailure(error);
        long now = System.nanoTime();
        long previous = lastWarning.get();
        if (now - previous >= WARNING_INTERVAL_NANOS && lastWarning.compareAndSet(previous, now)) {
            log.warn("Semantic evaluation unavailable for {} ({}); passing the response through unscreened",
                    context.operation(), cause);
        } else {
            log.debug("Semantic evaluation unavailable for {} ({})", context.operation(), cause);
        }
    }

    private String checkedPayload(Object item) {
        String payload = stringify(item);
        long maxBytes = properties.getMaxPayloadSize().toBytes();
        if (maxBytes > 0 && (payload.length() > maxBytes || payload.getBytes(UTF_8).length > maxBytes)) {
            throw new PayloadTooLargeException();
        }
        return payload;
    }

    private String stringify(Object item) {
        if (item instanceof String text) {
            return text;
        }
        try {
            return objectMapper.writeValueAsString(item);
        } catch (JsonProcessingException e) {
            // toString() can include fields the JSON form leaves out on purpose, so the item is not
            // screened at all. The Jackson exception is dropped: its message can quote the item's data.
            throw new UnserializablePayloadException();
        }
    }

    // A null verdict marks an item skipped because every detector permit was in use.
    private record Evaluation(String payload, SemanticVerdict verdict) {}

    private static class PayloadTooLargeException extends RuntimeException {}

    private static class UnserializablePayloadException extends RuntimeException {}
}
