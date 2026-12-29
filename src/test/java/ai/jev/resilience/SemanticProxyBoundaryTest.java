
// SPDX-License-Identifier: MIT

package ai.jev.resilience;

import ai.jev.resilience.annotation.SemanticCircuitBreaker;
import ai.jev.resilience.exception.SemanticFailureException;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class SemanticProxyBoundaryTest {

    private static final Duration WAIT = Duration.ofSeconds(10);

    private static final String MAINTENANCE =
            "Payment system under maintenance";

    private static final String HEALTHY =
            "{\"status\":\"ok\",\"error\":null}";

    private final ApplicationContextRunner runner =
            new ApplicationContextRunner()
                    .withUserConfiguration(App.class)
                    .withPropertyValues(
                            "resilience.semantic.provider=heuristic",
                            "resilience.semantic.fail-open=false",
                            "resilience.semantic.observe-only=false",
                            "resilience.semantic.threshold=0.85"
                    );

    /**
     * Demonstrates that calling an annotated method from another
     * method in the same instance bypasses the Spring AOP proxy.
     */
    @Test
    void selfInvocationBypassesSemanticCircuitBreaker() {

        runner.run(context -> {

            assertThat(context).hasNotFailed();

            LookupService service =
                    context.getBean(LookupService.class);

            StepVerifier.create(service.wrapper(MAINTENANCE))
                    .expectNext(MAINTENANCE)
                    .expectComplete()
                    .verify(WAIT);
        });
    }

    /**
     * Demonstrates that calling the annotated method through
     * another Spring-managed bean crosses the Spring proxy.
     */
    @Test
    void separateBeanInvocationTriggersSemanticFailure() {

        runner.run(context -> {

            assertThat(context).hasNotFailed();

            LookupCaller caller =
                    context.getBean(LookupCaller.class);

            StepVerifier.create(caller.lookup(MAINTENANCE))
                    .expectError(SemanticFailureException.class)
                    .verify(WAIT);
        });
    }

    /**
     * Healthy responses must pass unchanged through the
     * semantic circuit breaker.
     */
    @Test
    void separateBeanInvocationAllowsHealthyResponse() {

        runner.run(context -> {

            assertThat(context).hasNotFailed();

            LookupCaller caller =
                    context.getBean(LookupCaller.class);

            StepVerifier.create(caller.lookup(HEALTHY))
                    .expectNext(HEALTHY)
                    .expectComplete()
                    .verify(WAIT);
        });
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    static class App {

        @Bean
        LookupService lookupService() {
            return new LookupService();
        }

        @Bean
        LookupCaller lookupCaller(LookupService lookupService) {
            return new LookupCaller(lookupService);
        }
    }

    /**
     * Contains the annotated lookup method and an unannotated
     * wrapper that invokes it on the same instance.
     */
    static class LookupService {

        @SemanticCircuitBreaker
        public Mono<String> lookup(String body) {
            return Mono.just(body);
        }

        public Mono<String> wrapper(String body) {
            // Self-invocation: this call does not cross the Spring proxy.
            return lookup(body);
        }
    }

    /**
     * A separate Spring bean that calls LookupService through
     * its injected Spring-managed reference.
     */
    static class LookupCaller {

        private final LookupService lookupService;

        LookupCaller(LookupService lookupService) {
            this.lookupService = lookupService;
        }

        public Mono<String> lookup(String body) {
            // This call crosses the Spring proxy, so the aspect runs.
            return lookupService.lookup(body);
        }
    }
}
