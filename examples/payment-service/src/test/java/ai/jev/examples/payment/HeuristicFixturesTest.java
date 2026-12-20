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

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

 /**
  * Add anonymized response examples to FIXTURES with their expected outcome.
  * Run: ./mvnw -f examples/payment-service/pom.xml -Dtest=HeuristicFixturesTest test
  */
class HeuristicFixturesTest {

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(BuiltInProviderProperties.class)
    static class TestConfiguration {
    }

    private record Fixture(String name, String body, boolean expectedFailure) {}

    private static final List<Fixture> FIXTURES = List.of(
            new Fixture("healthy response",
                    "{\"status\":\"settled\"}", false),
            new Fixture("business rejection",
                    "{\"status\":\"declined\",\"code\":\"LIMIT_EXCEEDED\"}", false),
            new Fixture("maintenance response",
                    "{\"status\":\"error\",\"message\":\"Payment system under maintenance\"}", true),
            new Fixture("healthy message",
                    "{\"message\":\"No error detected\"}", false),
            new Fixture("empty error field",
                    "{\"error\":null}", false)
    );

    private static final SemanticContext CONTEXT =
            new SemanticContext("payment-status");

    @Test
    void demonstratesDefaultFalsePositiveAndSpecificPatterns() {

        try (AnnotationConfigApplicationContext context =
                     new AnnotationConfigApplicationContext(TestConfiguration.class)) {

            BuiltInProviderProperties properties =
                    context.getBean(BuiltInProviderProperties.class);

            HeuristicDetector defaults =
                    new HeuristicDetector(properties.heuristic().patterns());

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
    }

    private static boolean isFailure(HeuristicDetector detector, String body) {
        SemanticVerdict verdict = detector.evaluate(body, CONTEXT).block();
        return verdict != null && verdict.isFailure();
    }
}