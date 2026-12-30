// SPDX-License-Identifier: MIT

package ai.jev.resilience;

import ai.jev.resilience.config.BuiltInProviderProperties;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ProviderPropertiesRedactionTest {

    @Test
    void jevToStringRedactsSensitiveValues() {
        var properties = new BuiltInProviderProperties.Jev(
                "SYNTHETIC_JEV_API_KEY",
                "https://private-test.example",
                "SYNTHETIC_JEV_MODEL",
                Duration.ofSeconds(5),
                "SYNTHETIC_QUESTION_KEY",
                "SYNTHETIC_PRIVATE_INSTRUCTIONS"
        );

        assertThat(properties.toString()).isEqualTo("Jev[redacted]");
        assertThat(properties.toString())
                .doesNotContain("SYNTHETIC_JEV_API_KEY",
                        "private-test.example",
                        "SYNTHETIC_PRIVATE_INSTRUCTIONS");

        assertThat(properties.apiKey()).isEqualTo("SYNTHETIC_JEV_API_KEY");
        assertThat(properties.baseUrl()).isEqualTo("https://private-test.example");
        assertThat(properties.instructions()).isEqualTo("SYNTHETIC_PRIVATE_INSTRUCTIONS");
    }

    @Test
    void decisionToStringRedactsSensitiveValues() {
        var properties = new BuiltInProviderProperties.Decision(
                "SYNTHETIC_DECISION_API_KEY",
                "https://decision-private-test.example",
                "SYNTHETIC_DECISION_MODEL"
        );

        assertThat(properties.toString()).isEqualTo("Decision[redacted]");
        assertThat(properties.toString())
                .doesNotContain("SYNTHETIC_DECISION_API_KEY",
                        "decision-private-test.example",
                        "SYNTHETIC_DECISION_MODEL");

        assertThat(properties.apiKey()).isEqualTo("SYNTHETIC_DECISION_API_KEY");
        assertThat(properties.baseUrl()).isEqualTo("https://decision-private-test.example");
    }

    @Test
    void ollamaToStringRedactsSensitiveValues() {
        var properties = new BuiltInProviderProperties.Ollama(
                "https://ollama-private-test.example",
                "SYNTHETIC_OLLAMA_MODEL",
                "SYNTHETIC_OLLAMA_API_KEY"
        );

        assertThat(properties.toString()).isEqualTo("Ollama[redacted]");
        assertThat(properties.toString())
                .doesNotContain("ollama-private-test.example",
                        "SYNTHETIC_OLLAMA_MODEL",
                        "SYNTHETIC_OLLAMA_API_KEY");

        assertThat(properties.apiKey()).isEqualTo("SYNTHETIC_OLLAMA_API_KEY");
        assertThat(properties.model()).isEqualTo("SYNTHETIC_OLLAMA_MODEL");
    }

    @Test
    void cloudflareToStringRedactsSensitiveValues() {
        var properties = new BuiltInProviderProperties.Cloudflare(
                "SYNTHETIC_CLOUDFLARE_API_KEY",
                "https://cloudflare-private-test.example",
                "SYNTHETIC_CLOUDFLARE_MODEL",
                "SYNTHETIC_CLOUDFLARE_ACCOUNT"
        );

        assertThat(properties.toString()).isEqualTo("Cloudflare[redacted]");
        assertThat(properties.toString())
                .doesNotContain("SYNTHETIC_CLOUDFLARE_API_KEY",
                        "cloudflare-private-test.example",
                        "SYNTHETIC_CLOUDFLARE_ACCOUNT");

        assertThat(properties.apiKey()).isEqualTo("SYNTHETIC_CLOUDFLARE_API_KEY");
        assertThat(properties.accountId()).isEqualTo("SYNTHETIC_CLOUDFLARE_ACCOUNT");
    }

    @Test
    void customToStringRedactsSensitiveValues() {
        var properties = new BuiltInProviderProperties.Custom(
                "https://custom-private-test.example",
                "SYNTHETIC_CUSTOM_API_KEY",
                "SYNTHETIC_AUTH_HEADER",
                "SYNTHETIC_AUTH_PREFIX",
                "SYNTHETIC_REQUEST_TEMPLATE",
                "/score",
                "SYNTHETIC_FAILURE_POINTER",
                "SYNTHETIC_REASON_POINTER"
        );

        assertThat(properties.toString()).isEqualTo("Custom[redacted]");
        assertThat(properties.toString())
                .doesNotContain("custom-private-test.example",
                        "SYNTHETIC_CUSTOM_API_KEY",
                        "SYNTHETIC_REQUEST_TEMPLATE",
                        "SYNTHETIC_FAILURE_POINTER");

        assertThat(properties.apiKey()).isEqualTo("SYNTHETIC_CUSTOM_API_KEY");
        assertThat(properties.requestTemplate()).isEqualTo("SYNTHETIC_REQUEST_TEMPLATE");
        assertThat(properties.reasonPointer()).isEqualTo("SYNTHETIC_REASON_POINTER");
    }

    @Test
    void heuristicToStringRedactsConfiguredPatterns() {
        var properties = new BuiltInProviderProperties.Heuristic(
                List.of("SYNTHETIC_PRIVATE_PATTERN")
        );

        assertThat(properties.toString()).isEqualTo("Heuristic[redacted]");
        assertThat(properties.toString())
                .doesNotContain("SYNTHETIC_PRIVATE_PATTERN");

        assertThat(properties.patterns())
                .containsExactly("SYNTHETIC_PRIVATE_PATTERN");
    }

    @Test
    void outerPropertiesToStringRedactsNestedConfiguration() {
        var jev = new BuiltInProviderProperties.Jev(
                "SYNTHETIC_OUTER_JEV_KEY",
                "https://outer-private-test.example",
                "SYNTHETIC_MODEL",
                Duration.ofSeconds(5),
                "SYNTHETIC_QUESTION",
                "SYNTHETIC_INSTRUCTIONS"
        );

        var decision = new BuiltInProviderProperties.Decision(
                "SYNTHETIC_OUTER_DECISION_KEY",
                "https://decision-test.example",
                "SYNTHETIC_DECISION_MODEL"
        );

        var properties = new BuiltInProviderProperties(
                jev,
                decision,
                decision,
                decision,
                decision,
                decision,
                new BuiltInProviderProperties.Cloudflare(
                        "SYNTHETIC_CF_KEY",
                        "https://cf-test.example",
                        "SYNTHETIC_CF_MODEL",
                        "SYNTHETIC_CF_ACCOUNT"
                ),
                decision,
                new BuiltInProviderProperties.Custom(
                        "https://custom-test.example",
                        "SYNTHETIC_CUSTOM_KEY",
                        "Authorization",
                        "Bearer",
                        "SYNTHETIC_TEMPLATE",
                        "/score",
                        "/failure",
                        "/reason"
                ),
                new BuiltInProviderProperties.Heuristic(
                        List.of("SYNTHETIC_PATTERN")
                ),
                new BuiltInProviderProperties.Mock(0.5),
                new BuiltInProviderProperties.Ollama(
                        "https://ollama-test.example",
                        "SYNTHETIC_OLLAMA_MODEL",
                        "SYNTHETIC_OLLAMA_KEY"
                )
        );

        assertThat(properties.toString())
                .isEqualTo("BuiltInProviderProperties[redacted]");

        assertThat(properties.toString())
                .doesNotContain("SYNTHETIC_OUTER_JEV_KEY",
                        "SYNTHETIC_OUTER_DECISION_KEY",
                        "SYNTHETIC_CF_ACCOUNT",
                        "SYNTHETIC_CUSTOM_KEY",
                        "SYNTHETIC_TEMPLATE",
                        "SYNTHETIC_PATTERN",
                        "SYNTHETIC_OLLAMA_KEY");

        // Redaction must not change the actual configuration values.
        assertThat(properties.jev().apiKey()).isEqualTo("SYNTHETIC_OUTER_JEV_KEY");
        assertThat(properties.liquid().apiKey()).isEqualTo("SYNTHETIC_OUTER_DECISION_KEY");
        assertThat(properties.cloudflare().accountId()).isEqualTo("SYNTHETIC_CF_ACCOUNT");
        assertThat(properties.custom().requestTemplate()).isEqualTo("SYNTHETIC_TEMPLATE");
        assertThat(properties.heuristic().patterns()).containsExactly("SYNTHETIC_PATTERN");
        assertThat(properties.ollama().apiKey()).isEqualTo("SYNTHETIC_OLLAMA_KEY");
    }
}