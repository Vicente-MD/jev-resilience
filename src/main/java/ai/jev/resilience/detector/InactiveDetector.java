// SPDX-License-Identifier: MIT

package ai.jev.resilience.detector;

import reactor.core.publisher.Mono;

/**
 * The detector used when screening is not active: the Jev provider without an API key under
 * {@code fail-open}. Every item passes through unscreened. It is a named type, rather than a
 * detector that always scores zero, so that metrics can tell "no screening" apart from a real
 * detector that found nothing.
 */
public final class InactiveDetector implements SemanticFailureDetector {

    public static final InactiveDetector INSTANCE = new InactiveDetector();

    private static final SemanticVerdict UNSCREENED = SemanticVerdict.fromScore(0);

    private InactiveDetector() {
    }

    @Override
    public Mono<SemanticVerdict> evaluate(String responseBody, SemanticContext context) {
        return Mono.just(UNSCREENED);
    }
}
