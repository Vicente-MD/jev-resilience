// SPDX-License-Identifier: MIT

package ai.jev.examples.payment;

import ai.jev.resilience.config.BuiltInProviderProperties;
import ai.jev.resilience.detector.SemanticContext;
import ai.jev.resilience.detector.SemanticVerdict;
import ai.jev.resilience.provider.HeuristicDetector;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Add a case to {@code FIXTURES} with a descriptive name, a sanitized response body,
 * and the expected availability outcome. Run the test with
 * {@code ./mvnw -f examples/payment-service/pom.xml -Dtest=HeuristicFixturesTest test}.
 * Each failing assertion identifies the rule set and lists the fixture names for
 * false positives (healthy responses flagged) or false negatives (failures missed).
 * A passing test confirms the expected mismatch lists for these examples only.
 * These examples establish no general accuracy rate.
 */
class HeuristicFixturesTest {

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(BuiltInProviderProperties.class)
    static class TestConfiguration {
    }

    private record Fixture(String name, String body, boolean expectedFailure) {}

    private record Mismatches(List<String> falsePositives, List<String> falseNegatives) {}

    private static final List<Fixture> FIXTURES = List.of(
            new Fixture("healthy response",
                    "{\"status\":\"settled\"}", false),
            new Fixture("business rejection",
                    "{\"status\":\"declined\",\"code\":\"LIMIT_EXCEEDED\"}", false),
            new Fixture("maintenance response",
                    "{\"status\":\"error\",\"message\":\"Payment system under maintenance\"}", true),
            new Fixture("vendor outage",
                    "{\"status\":\"SERVICE_OFFLINE\",\"message\":\"Gateway unreachable\"}", true),
            new Fixture("healthy message",
                    "{\"message\":\"No error detected\"}", false),
            new Fixture("empty error field",
                    "{\"error\":null}", false)
    );

    private static final SemanticContext CONTEXT =
            new SemanticContext("payment-status");

    @Test
    void comparesFalsePositivesAndFalseNegatives() {
        try (AnnotationConfigApplicationContext context =
                     new AnnotationConfigApplicationContext(TestConfiguration.class)) {

            BuiltInProviderProperties properties =
                    context.getBean(BuiltInProviderProperties.class);

            HeuristicDetector defaults =
                    new HeuristicDetector(properties.heuristic().patterns());

            HeuristicDetector custom = new HeuristicDetector(List.of(
                    "SERVICE_OFFLINE",
                    "under maintenance"
            ));

            Mismatches defaultMismatches = collectMismatches(defaults);
            Mismatches customMismatches = collectMismatches(custom);

            assertAll(
                    () -> assertEquals(List.of("healthy message"), defaultMismatches.falsePositives(),
                            "Built-in defaults false positives"),
                    () -> assertEquals(List.of("vendor outage"), defaultMismatches.falseNegatives(),
                            "Built-in defaults false negatives"),
                    () -> assertEquals(List.of(), customMismatches.falsePositives(),
                            "Custom rules false positives"),
                    () -> assertEquals(List.of(), customMismatches.falseNegatives(),
                            "Custom rules false negatives")
            );
        }
    }

    private static Mismatches collectMismatches(HeuristicDetector detector) {
        List<String> falsePositives = new ArrayList<>();
        List<String> falseNegatives = new ArrayList<>();

        for (Fixture fixture : FIXTURES) {
            boolean actualFailure = isFailure(detector, fixture.body());
            if (actualFailure && !fixture.expectedFailure()) {
                falsePositives.add(fixture.name());
            } else if (!actualFailure && fixture.expectedFailure()) {
                falseNegatives.add(fixture.name());
            }
        }

        return new Mismatches(falsePositives, falseNegatives);
    }

    private static boolean isFailure(HeuristicDetector detector, String body) {
        SemanticVerdict verdict = detector.evaluate(body, CONTEXT).block();
        return verdict != null && verdict.isFailure();
    }
}
