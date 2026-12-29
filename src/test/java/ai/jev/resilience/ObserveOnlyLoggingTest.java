// SPDX-License-Identifier: MIT

package ai.jev.resilience;

import ai.jev.resilience.annotation.SemanticCircuitBreaker;
import ai.jev.resilience.aop.ReactiveSemanticCircuitBreakerAspect;
import ai.jev.resilience.config.SemanticResilienceProperties;
import ai.jev.resilience.detector.SemanticFailureDetector;
import ai.jev.resilience.detector.SemanticVerdict;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.Signature;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.lang.annotation.Annotation;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(OutputCaptureExtension.class)
class ObserveOnlyLoggingTest {
    private static final String BODY_MARKER = "synthetic-payment-body-marker";
    private static final String REASON_MARKER = "synthetic-verdict-reason-marker";
    private static final String DIAGNOSTIC = "would have been rejected";

    private final SemanticResilienceProperties properties = new SemanticResilienceProperties();
    private Logger aspectLogger;
    private Level previousLevel;

    @BeforeEach
    void enableObserveOnlyDebugLogging() {
        properties.setObserveOnly(true);
        aspectLogger = (Logger) LoggerFactory.getLogger(ReactiveSemanticCircuitBreakerAspect.class);
        previousLevel = aspectLogger.getLevel();
        aspectLogger.setLevel(Level.DEBUG);
    }

    @AfterEach
    void restoreLoggerState() {
        aspectLogger.setLevel(previousLevel);
    }

    @Test
    void matchingVerdictLogsOneDiagnosticWithoutPaymentDetails(CapturedOutput output)
            throws Throwable {
        SemanticFailureDetector detector = (body, context) ->
                Mono.just(new SemanticVerdict(0.99, true, REASON_MARKER));

        StepVerifier.create(screen(Mono.just(BODY_MARKER), detector))
                .expectNext(BODY_MARKER)
                .verifyComplete();

        String captured = output.getAll();
        assertThat(captured).contains("Observe-only: PaymentService.fetchStatus() " + DIAGNOSTIC)
                .contains("score 0.99")
                .doesNotContain(BODY_MARKER)
                .doesNotContain(REASON_MARKER);
        assertThat(captured.split(DIAGNOSTIC, -1)).hasSize(2);
    }

    @Test
    void passingVerdictLogsNoWouldRejectDiagnostic(CapturedOutput output) throws Throwable {
        SemanticFailureDetector detector = (body, context) ->
                Mono.just(new SemanticVerdict(0.10, false, REASON_MARKER));

        StepVerifier.create(screen(Mono.just(BODY_MARKER), detector))
                .expectNext(BODY_MARKER)
                .verifyComplete();

        assertThat(output.getAll()).doesNotContain(DIAGNOSTIC)
                .doesNotContain(BODY_MARKER)
                .doesNotContain(REASON_MARKER);
    }

    @SuppressWarnings("unchecked")
    private Mono<String> screen(Mono<String> input, SemanticFailureDetector detector)
            throws Throwable {
        var aspect = new ReactiveSemanticCircuitBreakerAspect(
                detector, new ObjectMapper(), properties, Duration.ofMillis(750));
        ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
        Signature signature = mock(Signature.class);
        when(signature.toLongString()).thenReturn("PaymentService.fetchStatus()");
        when(joinPoint.getSignature()).thenReturn(signature);
        when(joinPoint.proceed()).thenReturn(input);
        return (Mono<String>) aspect.around(joinPoint, new SemanticCircuitBreaker() {
            @Override
            public double confidenceThreshold() {
                return 0.85;
            }

            @Override
            public Class<? extends Annotation> annotationType() {
                return SemanticCircuitBreaker.class;
            }
        });
    }
}
