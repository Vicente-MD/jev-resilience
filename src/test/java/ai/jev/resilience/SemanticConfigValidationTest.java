// SPDX-License-Identifier: MIT

package ai.jev.resilience;

import ai.jev.resilience.aop.ReactiveSemanticCircuitBreakerAspect;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;

/** Tests startup validation diagnostics for invalid {@code resilience.semantic} settings. */
@ExtendWith(OutputCaptureExtension.class)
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
    void thresholdOfOneStartsWithOneWarning(CapturedOutput output) {
        runner.withPropertyValues("resilience.semantic.threshold=1.0")
                .run(context -> assertThat(context).hasNotFailed());

        assertThat(output.getAll())
                .containsOnlyOnce("resilience.semantic.threshold is 1.0")
                .contains("can never match");
    }

    @ParameterizedTest(name = "threshold {0} starts without the 1.0 warning")
    @ValueSource(strings = {"", "resilience.semantic.threshold=0.99"})
    void thresholdBelowOneStartsWithoutWarning(String property, CapturedOutput output) {
        ApplicationContextRunner configured = property.isEmpty() ? runner : runner.withPropertyValues(property);
        configured.run(context -> assertThat(context).hasNotFailed());

        assertThat(output.getAll()).doesNotContain("resilience.semantic.threshold is 1.0");
    }
    @Test
    void observeOnlyWithFailClosedFailsStartupNamingBothSettings() {
        runner.withPropertyValues("resilience.semantic.observe-only=true", "resilience.semantic.fail-open=false")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context).getFailure()
                            .hasRootCauseInstanceOf(IllegalArgumentException.class)
                            .getRootCause()
                            .hasMessageContaining("resilience.semantic.observe-only")
                            .hasMessageContaining("resilience.semantic.fail-open");
                });
    }

    @Test
    void observeOnlyWithFailOpenStarts() {
        runner.withPropertyValues("resilience.semantic.observe-only=true")
                .run(context -> assertThat(context).hasNotFailed());
    }

    @ParameterizedTest(name = "invalid {0} fails startup naming it")
    @ValueSource(strings = {"score-pointer", "failure-pointer", "reason-pointer"})
    void invalidCustomPointerFailsStartupNamingPropertyWithoutItsValue(String pointer) {
        String marker = "synthetic.marker.4711";
        runner.withPropertyValues(
                "resilience.semantic.provider=custom",
                "resilience.semantic.providers.custom.base-url=http://127.0.0.1:9/classify",
                "resilience.semantic.providers.custom." + pointer + "=" + marker)
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context).getFailure()
                        .hasRootCauseInstanceOf(IllegalArgumentException.class)
                        .getRootCause()
                        .hasMessageContaining("resilience.semantic.providers.custom." + pointer)
                        .hasMessageContaining("/classification/score");
                for (Throwable cause = context.getStartupFailure(); cause != null;
                        cause = cause.getCause()) {
                    assertThat(String.valueOf(cause.getMessage())).doesNotContain(marker);
                }
            });
    }

    @ParameterizedTest(name = "malformed {0} base-url fails startup naming it")
    @CsvSource({
        "custom, resilience.semantic.providers.custom.base-url=http://127.0.0.1:9/classify?token=synthetic.marker.4711 bad",
        "openai, resilience.semantic.providers.openai.base-url=http://127.0.0.1:9/v1?token=synthetic.marker.4711 bad"
    })
    void malformedBaseUrlFailsStartupNamingSettingWithoutItsValue(String provider, String baseUrl,
                                                                  CapturedOutput output) {
        String marker = "synthetic.marker.4711";
        runner.withPropertyValues(
                "resilience.semantic.provider=" + provider,
                "resilience.semantic.providers.openai.api-key=synthetic-key",
                baseUrl)
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context).getFailure()
                        .hasRootCauseInstanceOf(IllegalArgumentException.class)
                        .getRootCause()
                        .hasMessageContaining("resilience.semantic.providers." + provider + ".base-url")
                        .hasMessageContaining("percent-encoded");
                for (Throwable cause = context.getStartupFailure(); cause != null;
                        cause = cause.getCause()) {
                    assertThat(String.valueOf(cause.getMessage())).doesNotContain(marker);
                }
            });
        assertThat(output).doesNotContain(marker);
    }

    @Test
    void validCustomBaseUrlWithQueryStillStarts() {
        runner.withPropertyValues(
                "resilience.semantic.provider=custom",
                "resilience.semantic.providers.custom.base-url=http://127.0.0.1:9/classify?format=json&v=2")
            .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void validCustomPointersStillStart() {
        runner.withPropertyValues(
                "resilience.semantic.provider=custom",
                "resilience.semantic.providers.custom.base-url=http://127.0.0.1:9/classify",
                "resilience.semantic.providers.custom.score-pointer=/classification/score",
                "resilience.semantic.providers.custom.failure-pointer=",
                "resilience.semantic.providers.custom.reason-pointer=/classification/reason")
            .run(context -> assertThat(context).hasNotFailed());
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

    @ParameterizedTest
    @ValueSource(strings = {
        "{\"text\":\"Classify {{responseBody}} private-marker\"}",
        "{\"text\":\"private-marker\"}"
    })
    void customTemplateWithoutWholeValuePlaceholderWarnsOnceWithoutTemplate(String template,
                                                                            CapturedOutput output) {
        runner.withPropertyValues(
                "resilience.semantic.provider=custom",
                "resilience.semantic.providers.custom.base-url=http://127.0.0.1:9/classify",
                "resilience.semantic.providers.custom.request-template=" + template)
            .run(context -> assertThat(context).hasNotFailed());

        assertThat(output.getAll())
                .containsOnlyOnce("resilience.semantic.providers.custom.request-template")
                .doesNotContain("private-marker");
    }

    @Test
    void customTemplateWithWholeValuePlaceholderDoesNotWarn(CapturedOutput output) {
        // Default template.
        runner.withPropertyValues(
                "resilience.semantic.provider=custom",
                "resilience.semantic.providers.custom.base-url=http://127.0.0.1:9/classify")
            .run(context -> assertThat(context).hasNotFailed());
        // Placeholder nested in an array element.
        runner.withPropertyValues(
                "resilience.semantic.provider=custom",
                "resilience.semantic.providers.custom.base-url=http://127.0.0.1:9/classify",
                "resilience.semantic.providers.custom.request-template="
                        + "{\"inputs\":[{\"text\":\"{{responseBody}}\"}]}")
            .run(context -> assertThat(context).hasNotFailed());
        // Custom provider not selected (the runner defaults to mock).
        runner.withPropertyValues(
                "resilience.semantic.providers.custom.base-url=http://127.0.0.1:9/classify",
                "resilience.semantic.providers.custom.request-template="
                        + "{\"text\":\"private-marker\"}")
            .run(context -> assertThat(context).hasNotFailed());

        assertThat(output.getAll())
                .doesNotContain("resilience.semantic.providers.custom.request-template");
    }

        @Configuration(proxyBeanMethods = false)
        @EnableAutoConfiguration
        static class TestApp {
        }
        @ParameterizedTest
        @ValueSource(strings = {
            "{\"text\":\"{{responseBody}}\",\"marker\":\"synthetic.marker.4711\"",
            "{\"text\":\"{{responseBody}}\"} synthetic.marker.4711"
        })
        void malformedCustomTemplateFailsWithoutEchoingIt(String template, CapturedOutput output) {
            String marker = "synthetic.marker.4711";
            runner.withPropertyValues(
                    "resilience.semantic.provider=custom",
                    "resilience.semantic.providers.custom.base-url=http://127.0.0.1:9/classify",
                    "resilience.semantic.providers.custom.request-template=" + template)
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context).getFailure()
                            .hasRootCauseInstanceOf(IllegalArgumentException.class)
                            .getRootCause()
                            .hasMessageContaining(
                                    "resilience.semantic.providers.custom.request-template");
                    for (Throwable cause = context.getStartupFailure(); cause != null;
                            cause = cause.getCause()) {
                        assertThat(String.valueOf(cause.getMessage())).doesNotContain(marker);
                    }
                });
            assertThat(output).doesNotContain(marker);
    }


}
