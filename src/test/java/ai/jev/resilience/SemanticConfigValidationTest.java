// SPDX-License-Identifier: MIT

package ai.jev.resilience;

import ai.jev.resilience.aop.ReactiveSemanticCircuitBreakerAspect;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;

/** Tests startup validation diagnostics for invalid {@code resilience.semantic} settings. */
class SemanticConfigValidationTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(TestApp.class)
            .withPropertyValues("resilience.semantic.provider=mock");

    @ParameterizedTest(name = "{0} fails startup naming {1}")
    @CsvSource({
        "resilience.semantic.timeout=0ms, resilience.semantic.timeout",
        "resilience.semantic.timeout=-1s, resilience.semantic.timeout",
        "resilience.semantic.threshold=1.1, resilience.semantic.threshold",
        "resilience.semantic.threshold=-0.1, resilience.semantic.threshold",
        "resilience.semantic.max-payload-size=-1B, resilience.semantic.max-payload-size"
    })
    void invalidSemanticSettingFailsStartupAndNamesProperty(String property, String expectedProperty) {
        runner.withPropertyValues(property).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context).getFailure()
                    .hasRootCauseInstanceOf(IllegalArgumentException.class)
                    .getRootCause()
                    .hasMessageContaining(expectedProperty);
        });
    }

    @Test
    void invalidHeuristicPatternFailsStartupNamingItsIndex() {
        runner.withPropertyValues(
                "resilience.semantic.provider=heuristic",
                "resilience.semantic.providers.heuristic.patterns[0]=valid failure",
                "resilience.semantic.providers.heuristic.patterns[1]=[invalid(")
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context).getFailure()
                        .hasRootCauseInstanceOf(IllegalArgumentException.class)
                        .getRootCause()
                        .hasMessageContaining(
                                "resilience.semantic.providers.heuristic.patterns[1]")
                        .hasMessageNotContaining("[invalid(");
            });
    }

    @Test
    void mockProviderDoesNotCompileHeuristicPatterns() {
        runner.withPropertyValues(
                "resilience.semantic.providers.heuristic.patterns[0]=[invalid(")
            .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void zeroMaxPayloadSizeDisablesLimitAndStartsCleanly() {
        runner.withPropertyValues("resilience.semantic.max-payload-size=0B").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(ReactiveSemanticCircuitBreakerAspect.class);
        });
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    static class TestApp {
    }
}
