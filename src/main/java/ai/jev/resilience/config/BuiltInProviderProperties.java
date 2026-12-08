// SPDX-License-Identifier: MIT

package ai.jev.resilience.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;
import java.util.List;

/** Configuration for the providers included in this starter. */
@ConfigurationProperties("resilience.semantic.providers")
public record BuiltInProviderProperties(@DefaultValue Jev jev, @DefaultValue Decision liquid,
                                        @DefaultValue Decision fastino, @DefaultValue Decision perplexity,
                                        @DefaultValue Decision microsoft, @DefaultValue Decision openrouter,
                                        @DefaultValue Cloudflare cloudflare, @DefaultValue Decision openai,
                                        @DefaultValue Custom custom, @DefaultValue Heuristic heuristic,
                                        @DefaultValue Mock mock, @DefaultValue Ollama ollama) {
    public record Jev(String apiKey, String baseUrl, String model, Duration timeout,
                      String questionKey, String instructions) {}

    public record Decision(String apiKey, String baseUrl, String model) {}

    public record Ollama(@DefaultValue("http://localhost:11434") String baseUrl,
                         @DefaultValue("nimble") String model, String apiKey) {}

    public record Cloudflare(String apiKey, @DefaultValue("https://api.cloudflare.com") String baseUrl,
                             @DefaultValue("@cf/cloudflare/clef-flash") String model, String accountId) {}

    public record Custom(String baseUrl, String apiKey, @DefaultValue("Authorization") String apiKeyHeader,
                         String apiKeyPrefix, String requestTemplate,
                         @DefaultValue("/score") String scorePointer, String failurePointer,
                         String reasonPointer) {}

    public record Heuristic(@DefaultValue({
            // The word, unless it is a JSON key holding an empty value such as "error": null.
            "\\b(?:error|exception|failed)\\b(?!\"\\s*:\\s*(?:null\\b|false\\b|0\\b|\"\"|\\[\\s*]|\\{\\s*}))",
            "\\bunder\\s+maintenance\\b",
            "^\\s*at\\s+[\\w.$]+\\([^\\r\\n]+\\)"
    }) List<String> patterns) {}

    public record Mock(@DefaultValue("0") double score) {}
}
