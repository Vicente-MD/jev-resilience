// SPDX-License-Identifier: MIT

package ai.jev.resilience.config;

import ai.jev.resilience.client.JevEvaluationService;
import ai.jev.resilience.detector.SemanticFailureDetector;
import ai.jev.resilience.detector.InactiveDetector;
import ai.jev.resilience.detector.SemanticVerdict;
import ai.jev.resilience.provider.CustomHttpDetector;
import ai.jev.resilience.provider.HeuristicDetector;
import ai.jev.resilience.provider.OpenAiDecisionsDetector;
import ai.jev.resilience.provider.SystemOneDetector;
import ai.jev.resilience.spi.SemanticDetectorProvider;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.http.HttpHeaders;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.util.StringUtils;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.util.Map;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

/** Registers the provider factories shipped with the starter. */
@AutoConfiguration(before = SemanticResilienceAutoConfiguration.class,
        afterName = {
                "org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration",
                "org.springframework.boot.autoconfigure.web.reactive.function.client.WebClientAutoConfiguration",
                "org.springframework.boot.jackson2.autoconfigure.Jackson2AutoConfiguration",
                "org.springframework.boot.webclient.autoconfigure.WebClientAutoConfiguration"
        })
@EnableConfigurationProperties({BuiltInProviderProperties.class, JevResilienceProperties.class})
public class BuiltInSemanticProvidersAutoConfiguration {
    private static final Logger log = LoggerFactory.getLogger(BuiltInSemanticProvidersAutoConfiguration.class);

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "resilience.semantic", name = "provider", havingValue = "jev", matchIfMissing = true)
    @Conditional(JevKeyConfigured.class)
    public JevEvaluationService jevEvaluationService(ObjectProvider<WebClient.Builder> builders,
                                                     BuiltInProviderProperties properties,
                                                     JevResilienceProperties legacy) {
        var jev = properties.jev();
        var config = new JevResilienceProperties();
        config.setApiKey(StringUtils.hasText(jev.apiKey()) ? jev.apiKey() : legacy.getApiKey());
        config.setBaseUrl(orDefault(jev.baseUrl(), legacy.getBaseUrl()));
        config.setModel(orDefault(jev.model(), legacy.getModel()));
        config.setQuestionKey(orDefault(jev.questionKey(), legacy.getQuestionKey()));
        config.setInstructions(orDefault(jev.instructions(), legacy.getInstructions()));
        config.setTimeout(orDefault(jev.timeout(), legacy.getTimeout()));
        return new JevEvaluationService(builders.getIfAvailable(WebClient::builder), config);
    }

    @Bean
    SemanticDetectorProvider jevSemanticProvider(ObjectProvider<JevEvaluationService> services,
                                                 BuiltInProviderProperties properties,
                                                 JevResilienceProperties legacy,
                                                 ObjectProvider<SemanticResilienceProperties> shared) {
        return new Provider("jev", () -> {
            JevEvaluationService service = services.getIfAvailable();
            if (service != null) {
                return service;
            }
            if (!shared.getObject().isFailOpen()) {
                throw new IllegalArgumentException(
                        "resilience.semantic.providers.jev.api-key is required when fail-open is false");
            }
            // Kept from 0.1.1: without a key the starter stays inactive.
            log.warn("No Jev API key configured: responses are NOT screened. "
                    + "Set an api-key or choose another resilience.semantic.provider.");
            return InactiveDetector.INSTANCE;
        }, orDefault(properties.jev().timeout(), legacy.getTimeout()));
    }

    @Bean
    SemanticDetectorProvider liquidSemanticProvider(ObjectProvider<WebClient.Builder> builders,
                                                   BuiltInProviderProperties properties) {
        return systemOne("liquid", builders, properties.liquid(), "https://api.liquid.ai",
                "/decisions/v1/systemone", "d1.2", HttpHeaders.AUTHORIZATION);
    }

    @Bean
    SemanticDetectorProvider fastinoSemanticProvider(ObjectProvider<WebClient.Builder> builders,
                                                     BuiltInProviderProperties properties) {
        // Fastino stores request content unless told otherwise; response bodies may be sensitive.
        return systemOne("fastino", builders, properties.fastino(), "https://api.fastino.ai",
                "/v1/systemone", "fastino/GLiDE", "X-API-Key", Map.of("store", false));
    }

    @Bean
    SemanticDetectorProvider perplexitySemanticProvider(ObjectProvider<WebClient.Builder> builders,
                                                        BuiltInProviderProperties properties) {
        return systemOne("perplexity", builders, properties.perplexity(), "https://api.perplexity.ai",
                "/v1/decisions", "pplx-decider-flash-v1.3", HttpHeaders.AUTHORIZATION);
    }

    @Bean
    SemanticDetectorProvider microsoftSemanticProvider(ObjectProvider<WebClient.Builder> builders,
                                                       BuiltInProviderProperties properties) {
        return systemOne("microsoft", builders, properties.microsoft(), null,
                "/providers/microsoft/v1/systemone", null, "api-key");
    }

    @Bean
    SemanticDetectorProvider openRouterSemanticProvider(ObjectProvider<WebClient.Builder> builders,
                                                        BuiltInProviderProperties properties) {
        return systemOne("openrouter", builders, properties.openrouter(), "https://openrouter.ai",
                "/api/alpha/decisions", "typesafe/jev-1.14", HttpHeaders.AUTHORIZATION);
    }

    @Bean
    SemanticDetectorProvider ollamaSemanticProvider(ObjectProvider<WebClient.Builder> builders,
                                                    BuiltInProviderProperties properties) {
        var ollama = properties.ollama();
        // A local model may need to be loaded on first use, hence the longer default timeout.
        return new Provider("ollama", () -> new SystemOneDetector(
                client(builders, "ollama", ollama.baseUrl(), ollama.apiKey(), HttpHeaders.AUTHORIZATION),
                "/v1/systemone", required("ollama", "model", ollama.model()),
                SystemOneDetector.DEFAULT_QUESTION, SystemOneDetector.DEFAULT_INSTRUCTIONS),
                Duration.ofSeconds(5));
    }

    @Bean
    SemanticDetectorProvider cloudflareSemanticProvider(ObjectProvider<WebClient.Builder> builders,
                                                        BuiltInProviderProperties properties) {
        var cloudflare = properties.cloudflare();
        return new Provider("cloudflare", () -> {
            String account = required("cloudflare", "account-id", cloudflare.accountId());
            if (!account.matches("[a-zA-Z0-9_-]+")) {
                throw new IllegalArgumentException("Invalid Cloudflare account ID");
            }
            // The URL takes the catalog ID; the body takes its last segment (clef, clef-flash, ...).
            if (!cloudflare.model().matches("@cf/cloudflare/clef[a-z0-9-]*")) {
                throw new IllegalArgumentException("Cloudflare model must be a @cf/cloudflare/clef* ID");
            }
            String model = cloudflare.model().substring("@cf/cloudflare/".length());
            WebClient client = decisionClient(builders, "cloudflare", cloudflare.baseUrl(), cloudflare.apiKey(),
                    HttpHeaders.AUTHORIZATION);
            String path = "/client/v4/accounts/" + account + "/ai/run/" + cloudflare.model();
            return new SystemOneDetector(client, path, model, SystemOneDetector.DEFAULT_QUESTION,
                    SystemOneDetector.DEFAULT_INSTRUCTIONS, BuiltInSemanticProvidersAutoConfiguration::cloudflareResult);
        });
    }

    @Bean
    SemanticDetectorProvider openAiSemanticProvider(ObjectProvider<WebClient.Builder> builders,
                                                   BuiltInProviderProperties properties) {
        var openai = properties.openai();
        return new Provider("openai", () -> {
            WebClient client = decisionClient(builders, "openai",
                    orDefault(openai.baseUrl(), "https://api.openai.com/v1"), openai.apiKey(),
                    HttpHeaders.AUTHORIZATION);
            return new OpenAiDecisionsDetector(client, required("openai", "model",
                    orDefault(openai.model(), "gpt-6-luna")), SystemOneDetector.DEFAULT_QUESTION,
                    SystemOneDetector.DEFAULT_INSTRUCTIONS);
        });
    }

    private static SemanticDetectorProvider systemOne(String id, ObjectProvider<WebClient.Builder> builders,
                                                      BuiltInProviderProperties.Decision settings, String baseUrl,
                                                      String path, String model, String keyHeader) {
        return systemOne(id, builders, settings, baseUrl, path, model, keyHeader, Map.of());
    }

    private static SemanticDetectorProvider systemOne(String id, ObjectProvider<WebClient.Builder> builders,
                                                      BuiltInProviderProperties.Decision settings, String baseUrl,
                                                      String path, String model, String keyHeader,
                                                      Map<String, Object> extraFields) {
        return new Provider(id, () -> {
            WebClient client = decisionClient(builders, id, orDefault(settings.baseUrl(), baseUrl),
                    settings.apiKey(), keyHeader);
            return new SystemOneDetector(client, path, required(id, "model", orDefault(settings.model(), model)),
                    SystemOneDetector.DEFAULT_QUESTION, SystemOneDetector.DEFAULT_INSTRUCTIONS,
                    UnaryOperator.identity(), extraFields);
        });
    }

    private static WebClient decisionClient(ObjectProvider<WebClient.Builder> builders, String id,
                                            String baseUrl, String apiKey, String keyHeader) {
        return client(builders, id, baseUrl, required(id, "api-key", apiKey), keyHeader);
    }

    private static WebClient client(ObjectProvider<WebClient.Builder> builders, String id,
                                    String baseUrl, String key, String keyHeader) {
        URI url = httpUrl("resilience.semantic.providers." + id + ".base-url", required(id, "base-url", baseUrl));
        if (url.getRawQuery() != null) {
            throw new IllegalArgumentException("Decision provider base-url must not contain a query");
        }
        return builders.getIfAvailable(WebClient::builder).clone()
                .baseUrl(url.toString())
                .defaultCookies(Map::clear)
                .defaultHeaders(headers -> {
                    headers.clear();
                    if (StringUtils.hasText(key)) {
                        headers.set(keyHeader, HttpHeaders.AUTHORIZATION.equals(keyHeader) ? "Bearer " + key : key);
                    }
                })
                .build();
    }

    private static JsonNode cloudflareResult(JsonNode response) {
        JsonNode success = response.path("success");
        JsonNode errors = response.path("errors");
        if (!success.isBoolean() || !success.booleanValue() || response.hasNonNull("error")
                || (!errors.isMissingNode() && (!errors.isArray() || !errors.isEmpty()))) {
            throw new IllegalArgumentException("Cloudflare Workers AI returned an unsuccessful result");
        }
        return response.path("result");
    }

    private static String required(String id, String field, String value) {
        if (!StringUtils.hasText(value)) {
            throw new IllegalArgumentException("resilience.semantic.providers." + id + "." + field + " is required");
        }
        return value;
    }

    @Bean
    SemanticDetectorProvider customHttpSemanticProvider(ObjectProvider<WebClient.Builder> builders,
                                                        ObjectMapper mapper, BuiltInProviderProperties properties) {
        var custom = properties.custom();
        return new Provider("custom", () -> {
            URI endpoint = httpUrl("resilience.semantic.providers.custom.base-url", custom.baseUrl());
            JsonNode template = readTemplate(mapper, orDefault(custom.requestTemplate(), """
                    {"body":"{{responseBody}}"}
                    """));

            if (!containsResponseBodyPlaceholder(template)) {
                log.warn("resilience.semantic.providers.custom.request-template has no whole-value "
                        + "{{responseBody}} placeholder, so the detector will never receive the response body. "
                        + "Use \"{{responseBody}}\" as an entire JSON string value to substitute it.");
            }
            String prefix = orDefault(custom.apiKeyPrefix(),
                    "Authorization".equalsIgnoreCase(custom.apiKeyHeader()) ? "Bearer " : "");
            return new CustomHttpDetector(builders.getIfAvailable(WebClient::builder), endpoint,
                    custom.apiKey(), custom.apiKeyHeader(), prefix, template, custom.scorePointer(),
                    custom.failurePointer(), custom.reasonPointer());
        });
    }

    @Bean
    SemanticDetectorProvider heuristicSemanticProvider(BuiltInProviderProperties properties) {
        return new Provider("heuristic", () -> new HeuristicDetector(properties.heuristic().patterns()));
    }

    @Bean
    SemanticDetectorProvider mockSemanticProvider(BuiltInProviderProperties properties) {
        return new Provider("mock", () -> fixedScore(properties.mock().score()));
    }

    private static SemanticFailureDetector fixedScore(double score) {
        SemanticVerdict verdict = SemanticVerdict.fromScore(score);
        return (body, context) -> Mono.just(verdict);
    }

    private static URI httpUrl(String setting, String configuredUrl) {
        URI url;
        try {
            url = new URI(orDefault(configuredUrl, ""));
        } catch (URISyntaxException invalid) {
            // The parser's message repeats the whole value, which can hold a key or a token in its query,
            // so it is not kept as the cause.
            throw new IllegalArgumentException(setting + " is not a valid URL. Check it for spaces or other "
                    + "characters that must be percent-encoded.");
        }
        if (url.getHost() == null || url.getUserInfo() != null || url.getFragment() != null
                || !("http".equalsIgnoreCase(url.getScheme()) || "https".equalsIgnoreCase(url.getScheme()))) {
            throw new IllegalArgumentException("Provider base-url must be an absolute HTTP(S) URL without user info or a fragment");
        }
        return url;
    }

    private static JsonNode readTemplate(ObjectMapper mapper, String template) {
        try {
            JsonNode node = mapper.readerFor(JsonNode.class).with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readValue(template);
            if (node == null || !node.isObject()) {
                throw new IllegalArgumentException("resilience.semantic.providers.custom.request-template must be a JSON object");
            }
            return node;
        } catch (JsonProcessingException error) {
            throw new IllegalArgumentException("resilience.semantic.providers.custom.request-template must be valid JSON");
        }
    }

    private static boolean containsResponseBodyPlaceholder(JsonNode node) {
        if (node.isTextual()) {
            return "{{responseBody}}".equals(node.textValue());
        }
        for (JsonNode child : node) {
            if (containsResponseBodyPlaceholder(child)) {
                return true;
            }
        }
        return false;
    }

    private static <T> T orDefault(T value, T fallback) {
        return value == null ? fallback : value;
    }

    static class JevKeyConfigured implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            Binder binder = Binder.get(context.getEnvironment());
            return Stream.of("resilience.semantic.providers.jev.api-key", "typesafe.jev.api-key")
                    .anyMatch(name -> StringUtils.hasText(binder.bind(name, String.class).orElse("")));
        }
    }

    private record Provider(String id, Supplier<SemanticFailureDetector> factory,
                            Duration defaultTimeout) implements SemanticDetectorProvider {
        private Provider(String id, Supplier<SemanticFailureDetector> factory) {
            this(id, factory, Duration.ofMillis(750));
        }

        @Override
        public SemanticFailureDetector create() {
            return factory.get();
        }
    }
}
