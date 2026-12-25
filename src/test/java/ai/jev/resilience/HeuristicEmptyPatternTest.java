// SPDX-License-Identifier: MIT

package ai.jev.resilience;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;

/** Tests the startup warning for an empty {@code resilience.semantic.providers.heuristic.patterns} rule. */
@ExtendWith(OutputCaptureExtension.class)
class HeuristicEmptyPatternTest {
    private static final String PROPERTY = "resilience.semantic.providers.heuristic.patterns";

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(TestApp.class);

    @Test
    void emptyPatternStartsAndWarnsOnceNamingItsIndex(CapturedOutput output) {
        String marker = "synthetic.marker.4711";
        runner.withPropertyValues(
                "resilience.semantic.provider=heuristic",
                PROPERTY + "[0]=" + marker,
                PROPERTY + "[1]=")
            .run(context -> assertThat(context).hasNotFailed());

        assertThat(output.getAll())
                .containsOnlyOnce(PROPERTY + "[1]")
                .contains("matches every response")
                .doesNotContain(marker);
    }

    @Test
    void defaultAndValidCustomPatternsDoNotWarn(CapturedOutput output) {
        runner.withPropertyValues("resilience.semantic.provider=heuristic")
            .run(context -> assertThat(context).hasNotFailed());
        runner.withPropertyValues(
                "resilience.semantic.provider=heuristic",
                PROPERTY + "[0]=SERVICE_OFFLINE",
                PROPERTY + "[1]=upstream\\s+timeout")
            .run(context -> assertThat(context).hasNotFailed());

        assertThat(output.getAll()).doesNotContain(PROPERTY);
    }

    @Test
    void emptyPatternForUnselectedHeuristicProviderDoesNotWarn(CapturedOutput output) {
        runner.withPropertyValues(
                "resilience.semantic.provider=mock",
                PROPERTY + "[0]=SERVICE_OFFLINE",
                PROPERTY + "[1]=")
            .run(context -> assertThat(context).hasNotFailed());

        assertThat(output.getAll()).doesNotContain(PROPERTY);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    static class TestApp {
    }
}
