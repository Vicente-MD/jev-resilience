// SPDX-License-Identifier: MIT

package ai.jev.examples.payment;

import ai.jev.resilience.detector.SemanticContext;
import ai.jev.resilience.detector.SemanticVerdict;
import ai.jev.resilience.provider.HeuristicDetector;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class HeuristicFixturesTest {

    private record Fixture(String name, String body, boolean expectedFailure) {}

    private static final List<Fixture> FIXTURES = List.of(
            new Fixture("healthy response",
                    "{\"status\":\"settled\"}", false),
            new Fixture("business rejection",
                    "{\"status\":\"declined\",\"code\":\"LIMIT_EXCEEDED\"}", false),
            new Fixture("maintenance response",
                    "{\"status\":\"error\",\"message\":\"Payment system under maintenance\"}", true),
            new Fixture("healthy message",
                    "{\"message\":\"No error detected\"}", false)
    );

    private static final SemanticContext CONTEXT =
            new SemanticContext("payment-status");

    @Test
    void demonstratesDefaultFalsePositiveAndSpecificPatterns() {

        HeuristicDetector defaults = new HeuristicDetector(List.of(
                "error",
                "exception",
                "failed",
                "under maintenance"
        ));

        HeuristicDetector specific = new HeuristicDetector(List.of(
                "SERVICE_OFFLINE",
                "under maintenance"
        ));

        for (Fixture fixture : FIXTURES) {

            boolean actualDefault = isFailure(defaults, fixture.body());
            boolean actualSpecific = isFailure(specific, fixture.body());

            assertEquals(
                    fixture.name().equals("healthy message"),
                    actualDefault != fixture.expectedFailure(),
                    fixture.name() + " default configuration mismatch"
            );

            assertEquals(
                    fixture.expectedFailure(),
                    actualSpecific,
                    fixture.name() + " specific configuration mismatch"
            );
        }
    }

    private static boolean isFailure(HeuristicDetector detector, String body) {
        SemanticVerdict verdict = detector.evaluate(body, CONTEXT).block();
        return verdict != null && verdict.isFailure();
    }
}