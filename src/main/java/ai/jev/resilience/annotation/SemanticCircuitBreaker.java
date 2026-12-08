// SPDX-License-Identifier: MIT

package ai.jev.resilience.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Screens values emitted by an annotated WebFlux Mono or Flux method. */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface SemanticCircuitBreaker {

    /** Marker meaning "use {@code resilience.semantic.threshold}". */
    double INHERIT_THRESHOLD = -1;

    /** @return a threshold from 0 to 1 for this method; omit it to use the application threshold */
    double confidenceThreshold() default INHERIT_THRESHOLD;
}
