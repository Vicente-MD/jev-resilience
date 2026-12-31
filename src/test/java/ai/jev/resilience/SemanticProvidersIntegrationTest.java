// SPDX-License-Identifier: MIT

package ai.jev.resilience;

import ai.jev.resilience.annotation.SemanticCircuitBreaker;
import ai.jev.resilience.client.JevEvaluationService;
import ai.jev.resilience.detector.SemanticFailureDetector;
import ai.jev.resilience.detector.SemanticVerdict;
import ai.jev.resilience.exception.SemanticEvaluationException;
import ai.jev.resilience.exception.SemanticFailureException;
import ai.jev.resilience.spi.SemanticDetectorProvider;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import reactor.test.StepVerifierOptions;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class SemanticProvidersIntegrationTest {
    private static final String BODY = "{\"status\":\"ok\",\"message\":\"System under maintenance\"}";
    private static final Duration TEST_TIMEOUT = Duration.ofSeconds(10);
    private static final String CUSTOM_TEMPLATE =
            "{\"inputs\":[\"{{responseBody}}\",\"{{operation}}\"],\"version\":2}";
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(TestApplication.class);

    @Test
    void defaultJevWithoutCredentialsPassesThrough() {
        runner.withPropertyValues("typesafe.jev.api-key=")
                .run(context -> expectSuccess(context.getBean(PaymentService.class)));
    }

    @Test
    void jevUsesNewSettingsAheadOfLegacyAndRetainsLegacyQuestion() throws IOException {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            json(server, """
                    {"answers":{"maintenance":{"type":"noul","noul":0.93}}}
                    """);
            json(server, "{}");
            runner.withPropertyValues(
                    "typesafe.jev.base-url=" + server.url("/"),
                    "typesafe.jev.api-key=legacy-placeholder",
                    "typesafe.jev.question-key=maintenance",
                    "typesafe.jev.timeout=5s",
                    "resilience.semantic.providers.jev.api-key=new-placeholder")
                    .run(context -> {
                        assertThat(context).hasSingleBean(JevEvaluationService.class);
                        PaymentService service = context.getBean(PaymentService.class);
                        expectFailure(service);
                        RecordedRequest request = takeRequest(server);
                        assertThat(request.getPath()).isEqualTo("/v1/systemone");
                        assertThat(request.getHeader("Authorization")).isEqualTo("Bearer new-placeholder");
                        JsonNode body = context.getBean(ObjectMapper.class).readTree(request.getBody().readUtf8());
                        assertThat(body.path("state").textValue()).isEqualTo(BODY);
                        assertThat(body.at("/questions/maintenance/type").textValue()).isEqualTo("noul");
                        expectSuccess(service);
                        assertThat(server.getRequestCount()).isEqualTo(2);
                    });
        }
    }

    @Test
    void jevStillActivatesWithOnlyLegacyProperties() throws IOException {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            json(server, """
                    {"answers":{"is_silent_failure":{"type":"noul","noul":0.93}}}
                    """);
            runner.withPropertyValues(
                    "typesafe.jev.base-url=" + server.url("/"),
                    "typesafe.jev.api-key=legacy-placeholder",
                    "typesafe.jev.timeout=5s")
                    .run(context -> {
                        expectFailure(context.getBean(PaymentService.class));
                        assertThat(takeRequest(server).getHeader("Authorization")).isEqualTo("Bearer legacy-placeholder");
                    });
        }
    }

    @ParameterizedTest(name = "{0} uses its documented System One contract")
    @MethodSource("systemOneContracts")
    void systemOneProvidersPreservePositivePolarity(String provider, String path, String model,
                                                    String header, String headerValue, List<String> extraSettings)
            throws IOException {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            json(server, noul(0.96, provider));
            json(server, noul(0.01, provider));
            String prefix = "resilience.semantic.providers." + provider + ".";
            runner.withPropertyValues("resilience.semantic.provider=" + provider,
                            "resilience.semantic.timeout=5s", prefix + "base-url=" + server.url("/"),
                            prefix + "api-key=test-placeholder")
                    .withPropertyValues(extraSettings.toArray(String[]::new))
                    .run(context -> {
                        PaymentService service = context.getBean(PaymentService.class);
                        expectFailure(service);
                        RecordedRequest request = takeRequest(server);
                        assertThat(request.getMethod()).isEqualTo("POST");
                        assertThat(request.getPath()).isEqualTo(path);
                        assertThat(request.getHeader(header)).isEqualTo(headerValue);
                        assertThat(request.getHeader("Content-Type")).contains("application/json");
                        JsonNode body = context.getBean(ObjectMapper.class).readTree(request.getBody().readUtf8());
                        assertThat(body.path("model").textValue()).isEqualTo(model);
                        assertThat(body.path("state").textValue()).isEqualTo(BODY);
                        assertThat(body.at("/questions/is_silent_failure/type").textValue()).isEqualTo("noul");
                        assertThat(body.at("/questions/is_silent_failure/instructions").textValue())
                                .contains("silent failure");
                        assertThat(body.path("questions").size()).isOne();
                        expectSuccess(service);
                        assertThat(server.getRequestCount()).isEqualTo(2);
                    });
        }
    }

    static Stream<Arguments> systemOneContracts() {
        String bearer = "Bearer test-placeholder";
        String cloudflare = "resilience.semantic.providers.cloudflare.";
        return Stream.of(
                Arguments.of("jev", "/v1/systemone", "jev-latest", "Authorization", bearer, List.of()),
                Arguments.of("liquid", "/decisions/v1/systemone", "d1.2", "Authorization", bearer, List.of()),
                Arguments.of("liquid", "/decisions/v1/systemone", "d1.2-ultra", "Authorization", bearer,
                        List.of("resilience.semantic.providers.liquid.model=d1.2-ultra")),
                Arguments.of("fastino", "/v1/systemone", "fastino/GLiDE", "X-API-Key", "test-placeholder", List.of()),
                Arguments.of("perplexity", "/v1/decisions", "pplx-decider-flash-v1.3", "Authorization", bearer, List.of()),
                Arguments.of("perplexity", "/v1/decisions", "pplx-decider-v1.3", "Authorization", bearer,
                        List.of("resilience.semantic.providers.perplexity.model=pplx-decider-v1.3")),
                Arguments.of("microsoft", "/providers/microsoft/v1/systemone", "production-deployment", "api-key",
                        "test-placeholder", List.of("resilience.semantic.providers.microsoft.model=production-deployment")),
                Arguments.of("openrouter", "/api/alpha/decisions", "typesafe/jev-1.14", "Authorization", bearer, List.of()),
                Arguments.of("cloudflare", "/client/v4/accounts/test-account/ai/run/@cf/cloudflare/clef-flash",
                        "clef-flash", "Authorization", bearer, List.of(cloudflare + "account-id=test-account")));
    }

    @Test
    void cloudflareUsesClefOverrideAndRejectsUnsuccessfulEnvelopes() throws IOException {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            json(server, noul(0.96, "cloudflare"));
            json(server, noul(0.96, "cloudflare").replace("\"success\":true", "\"success\":false"));
            runner.withPropertyValues("resilience.semantic.provider=cloudflare", "resilience.semantic.timeout=5s",
                            "resilience.semantic.providers.cloudflare.base-url=" + server.url("/"),
                            "resilience.semantic.providers.cloudflare.api-key=test-placeholder",
                            "resilience.semantic.providers.cloudflare.account-id=test-account",
                            "resilience.semantic.providers.cloudflare.model=@cf/cloudflare/clef")
                    .run(context -> {
                        PaymentService service = context.getBean(PaymentService.class);
                        expectFailure(service);
                        RecordedRequest request = takeRequest(server);
                        assertThat(request.getPath()).endsWith("/@cf/cloudflare/clef");
                        assertThat(context.getBean(ObjectMapper.class).readTree(request.getBody().readUtf8())
                                .path("model").textValue()).isEqualTo("clef");
                        expectSuccess(service);
                    });
        }
    }

    @Test
    void openAiUsesDecisionsAndRejectsRefusalsAndMismatchedAnswers() throws IOException {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            json(server, """
                    {"model":"gpt-6-luna","answers":[{"type":"predicate","name":"is_silent_failure","probability":0.96}]}
                    """);
            json(server, """
                    {"answers":[{"type":"predicate","name":"is_silent_failure","probability":0.01}]}
                    """);
            json(server, """
                    {"answers":[{"type":"refusal","name":"is_silent_failure"}]}
                    """);
            json(server, """
                    {"answers":[{"type":"predicate","name":"unrelated","probability":0.99}]}
                    """);
            runner.withPropertyValues("resilience.semantic.provider=openai", "resilience.semantic.timeout=5s",
                            "resilience.semantic.providers.openai.base-url=" + server.url("/v1"),
                            "resilience.semantic.providers.openai.api-key=test-placeholder")
                    .run(context -> {
                        PaymentService service = context.getBean(PaymentService.class);
                        expectFailure(service);
                        RecordedRequest request = takeRequest(server);
                        assertThat(request.getMethod()).isEqualTo("POST");
                        assertThat(request.getPath()).isEqualTo("/v1/decisions");
                        assertThat(request.getHeader("Authorization")).isEqualTo("Bearer test-placeholder");
                        JsonNode body = context.getBean(ObjectMapper.class).readTree(request.getBody().readUtf8());
                        assertThat(body.path("model").textValue()).isEqualTo("gpt-6-luna");
                        assertThat(body.path("input").textValue()).isEqualTo(BODY);
                        assertThat(body.at("/questions/0/type").textValue()).isEqualTo("predicate");
                        assertThat(body.at("/questions/0/name").textValue()).isEqualTo("is_silent_failure");
                        assertThat(body.at("/questions/0/instructions").textValue()).contains("silent failure");
                        expectSuccess(service);
                        expectSuccess(service);
                        expectSuccess(service);
                        assertThat(server.getRequestCount()).isEqualTo(4);
                    });
        }
    }

    @Test
    void mapsInvalidNoulResponsesAndHttpErrorsToEvaluationErrorsInFailClosedMode() throws IOException {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            json(server, "{");
            json(server, "{}");
            json(server, """
                    {"answers":{"is_silent_failure":{"type":"noul","noul":"0.99"}}}
                    """);
            json(server, noul(1.1, "fastino"));
            json(server, """
                    {"answers":{"is_silent_failure":{"type":"refusal","noul":0.99}}}
                    """);
            server.enqueue(new MockResponse().setResponseCode(302).setHeader("Content-Type", "application/json")
                    .setBody(noul(0.99, "fastino")));
            server.enqueue(new MockResponse().setResponseCode(503));
            runner.withPropertyValues("resilience.semantic.provider=fastino", "resilience.semantic.timeout=5s",
                            "resilience.semantic.fail-open=false",
                            "resilience.semantic.providers.fastino.base-url=" + server.url("/"),
                            "resilience.semantic.providers.fastino.api-key=test-placeholder")
                    .run(context -> {
                        PaymentService service = context.getBean(PaymentService.class);
                        for (int index = 0; index < 7; index++) {
                            StepVerifier.create(service.fetchStatus())
                                    .expectError(SemanticEvaluationException.class).verify(TEST_TIMEOUT);
                        }
                        assertThat(server.getRequestCount()).isEqualTo(7);
                    });
        }
    }

    private static String noul(double probability, String provider) {
        String confidence = switch (provider) {
            case "fastino", "openrouter" -> ",\"confidence\":0.99";
            default -> "";
        };
        String answer = """
                {"answers":{"is_silent_failure":{"type":"noul","noul":%s%s}}}
                """.formatted(probability, confidence).strip();
        if ("cloudflare".equals(provider)) {
            return "{\"success\":true,\"errors\":[],\"messages\":[],\"result\":" + answer + "}";
        }
        return answer;
    }

    @Test
    void customHttpMapsNestedInputsAndOutputs() throws IOException {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            json(server, """
                    {"results":[{"confidence":0.91,"bad":true,"detail":"maintenance"}]}
                    """);
            json(server, """
                    {"results":[{"confidence":0.91,"bad":false}]}
                    """);
            runner.withPropertyValues(
                    "resilience.semantic.provider=custom",
                    "resilience.semantic.timeout=5s",
                    "resilience.semantic.providers.custom.base-url=" + server.url("/classify?format=json"),
                    "resilience.semantic.providers.custom.api-key=test-placeholder",
                    "resilience.semantic.providers.custom.api-key-header=X-Api-Key",
                    "resilience.semantic.providers.custom.request-template=" + CUSTOM_TEMPLATE,
                    "resilience.semantic.providers.custom.score-pointer=/results/0/confidence",
                    "resilience.semantic.providers.custom.failure-pointer=/results/0/bad",
                    "resilience.semantic.providers.custom.reason-pointer=/results/0/detail")
                    .run(context -> {
                        PaymentService service = context.getBean(PaymentService.class);
                        expectFailure(service);
                        RecordedRequest request = takeRequest(server);
                        assertThat(request.getPath()).isEqualTo("/classify?format=json");
                        assertThat(request.getHeader("X-Api-Key")).isEqualTo("test-placeholder");
                        JsonNode body = context.getBean(ObjectMapper.class).readTree(request.getBody().readUtf8());
                        assertThat(body.at("/inputs/0").textValue()).isEqualTo(BODY);
                        assertThat(body.at("/inputs/1").textValue()).contains("PaymentService", "fetchStatus");
                        assertThat(body.path("version").intValue()).isEqualTo(2);
                        expectSuccess(service);
                    });
        }
    }

    @Test
    void customHttpBindsEachRequestFromAFreshCopyOfTheTemplate() throws IOException {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            json(server, """
                    {"results":[{"confidence":0.02,"bad":false}]}
                    """);
            json(server, """
                    {"results":[{"confidence":0.03,"bad":false}]}
                    """);
            runner.withPropertyValues(
                    "resilience.semantic.provider=custom",
                    "resilience.semantic.timeout=5s",
                    "resilience.semantic.providers.custom.base-url=" + server.url("/classify?format=json"),
                    "resilience.semantic.providers.custom.request-template=" + CUSTOM_TEMPLATE,
                    "resilience.semantic.providers.custom.score-pointer=/results/0/confidence",
                    "resilience.semantic.providers.custom.failure-pointer=/results/0/bad",
                    "resilience.semantic.providers.custom.reason-pointer=/results/0/detail")
                    .run(context -> {
                        PaymentService service = context.getBean(PaymentService.class);
                        ObjectMapper mapper = context.getBean(ObjectMapper.class);

                        // Two calls through the same detector instance in one context.
                        expectSuccess(service);
                        StepVerifier.create(service.healthy())
                                .expectNext("Payment accepted")
                                .expectComplete()
                                .verify(TEST_TIMEOUT);

                        JsonNode first = mapper.readTree(takeRequest(server).getBody().readUtf8());
                        JsonNode second = mapper.readTree(takeRequest(server).getBody().readUtf8());

                        // Each request carries its own payload and operation name.
                        assertThat(first.at("/inputs/0").textValue()).isEqualTo(BODY);
                        assertThat(first.at("/inputs/1").textValue()).contains("PaymentService", "fetchStatus");
                        assertThat(second.at("/inputs/0").textValue()).isEqualTo("Payment accepted");
                        assertThat(second.at("/inputs/1").textValue()).contains("PaymentService", "healthy")
                                .doesNotContain("fetchStatus");
                        // Nothing from the first payment is carried over into the second request.
                        assertThat(second.toString()).doesNotContain("System under maintenance");

                        // The static part of the template is unchanged in both requests.
                        assertThat(first.path("version").intValue()).isEqualTo(2);
                        assertThat(second.path("version").intValue()).isEqualTo(2);
                        assertThat(second.path("inputs").size()).isEqualTo(2);

                        assertThat(server.getRequestCount()).isEqualTo(2);
                    });
        }
    }

    @Test
    void invalidCustomVerdictsAreEvaluationErrorsEvenWithHighScores() throws IOException {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            String[] invalidVerdicts = {
                    "{\"score\":\"0.99\",\"failure\":true}",
                    "{\"score\":1.1,\"failure\":true}",
                    "{\"score\":0.99}",
                    "{\"score\":0.99,\"failure\":\"true\"}",
                    "{\"score\":0.99,\"failure\":true,\"reason\":42}"
            };
            for (String verdict : invalidVerdicts) {
                json(server, verdict);
            }
            json(server, "{\"score\":0.99,\"failure\":true}");
            runner.withPropertyValues(
                    "resilience.semantic.provider=custom",
                    "resilience.semantic.timeout=5s",
                    "resilience.semantic.fail-open=false",
                    "resilience.semantic.providers.custom.base-url=" + server.url("/classify"),
                    "resilience.semantic.providers.custom.failure-pointer=/failure",
                    "resilience.semantic.providers.custom.reason-pointer=/reason")
                    .run(context -> {
                        PaymentService service = context.getBean(PaymentService.class);
                        for (String verdict : invalidVerdicts) {
                            var options = StepVerifierOptions.create().scenarioName(verdict);
                            StepVerifier.create(service.fetchStatus(), options)
                                    .expectError(SemanticEvaluationException.class)
                                    .verify(TEST_TIMEOUT);
                        }
                        expectFailure(service);
                    });
        }
    }

    @Test
    void mockUsesTheConfiguredScore() {
        runner.withPropertyValues("resilience.semantic.provider=mock", "resilience.semantic.providers.mock.score=0.9")
                .run(context -> expectFailure(context.getBean(PaymentService.class)));
        runner.withPropertyValues("resilience.semantic.provider=mock")
                .run(context -> expectSuccess(context.getBean(PaymentService.class)));
    }

    @Test
    void heuristicMatchesFailurePatternsAndSupportsOverrides() {
        runner.withPropertyValues("resilience.semantic.provider=heuristic").run(context -> {
            PaymentService payments = context.getBean(PaymentService.class);
            expectFailure(payments);
            StepVerifier.create(payments.healthy()).expectNext("Payment accepted").verifyComplete();
        });
        runner.withPropertyValues("resilience.semantic.provider=heuristic",
                        "resilience.semantic.providers.heuristic.patterns[0]=a custom failure")
                .run(context -> expectSuccess(context.getBean(PaymentService.class)));
    }

    @Test
    void pluginCanRegisterAProviderAndUnknownProviderFailsStartup() {
        runner.withUserConfiguration(Plugin.class).withPropertyValues("resilience.semantic.provider=plugin")
                .run(context -> expectFailure(context.getBean(PaymentService.class)));
        runner.withPropertyValues("resilience.semantic.provider=missing")
                .run(context -> assertThat(context.getStartupFailure())
                        .hasStackTraceContaining("Unknown semantic detector provider: missing"));
    }

    @Test
    void providerReturningNullFailsStartupInBothFailOpenModes() {
        for (String failOpen : List.of("true", "false")) {
            // The counter is reset for each context, so it only counts the calls made while
            // this one startup runs: a factory called twice would show up as 2.
            NullProviderPlugin.CREATE_CALLS.set(0);
            runner.withUserConfiguration(NullProviderPlugin.class)
                    .withPropertyValues(
                            "resilience.semantic.provider=broken",
                            "resilience.semantic.fail-open=" + failOpen)
                    .run(context -> {
                        assertThat(context).hasFailed();
                        Throwable rootCause = rootCauseOf(context.getStartupFailure());
                        assertThat(rootCause)
                                .isInstanceOf(IllegalStateException.class)
                                .hasMessageContaining("broken")
                                .hasMessageContaining("returned null from create");
                        assertThat(NullProviderPlugin.CREATE_CALLS.get())
                                .as("provider.create() calls for fail-open=%s", failOpen)
                                .isEqualTo(1);
                    });
        }
    }

    @Test
    void unselectedProviderFactoryIsNeverCalled() {
        NullProviderPlugin.CREATE_CALLS.set(0);
        runner.withUserConfiguration(NullProviderPlugin.class)
                .withPropertyValues("resilience.semantic.provider=mock")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(PaymentService.class)).isNotNull();
                    assertThat(NullProviderPlugin.CREATE_CALLS.get()).isZero();
                });
    }

    private static Throwable rootCauseOf(Throwable failure) {
        Throwable cause = failure;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        return cause;
    }

    private static void expectFailure(PaymentService service) {
        StepVerifier.create(service.fetchStatus()).expectError(SemanticFailureException.class).verify(TEST_TIMEOUT);
    }

    private static void expectSuccess(PaymentService service) {
        StepVerifier.create(service.fetchStatus()).expectNext(BODY).expectComplete().verify(TEST_TIMEOUT);
    }

    private static void json(MockWebServer server, String body) {
        server.enqueue(new MockResponse().setHeader("Content-Type", "application/json").setBody(body));
    }

    private static RecordedRequest takeRequest(MockWebServer server) throws InterruptedException {
        RecordedRequest request = server.takeRequest(5, TimeUnit.SECONDS);
        assertThat(request).isNotNull();
        return request;
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    static class TestApplication {
        @Bean
        PaymentService paymentService() {
            return new PaymentService();
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class Plugin {
        @Bean
        SemanticDetectorProvider plugin() {
            return new SemanticDetectorProvider() {
                @Override
                public String id() {
                    return "plugin";
                }

                @Override
                public SemanticFailureDetector create() {
                    return (body, context) -> Mono.just(new SemanticVerdict(0.97, true, null));
                }
            };
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class NullProviderPlugin {
        static final AtomicInteger CREATE_CALLS = new AtomicInteger(0);

        @Bean
        SemanticDetectorProvider brokenProvider() {
            return new SemanticDetectorProvider() {
                @Override
                public String id() {
                    return "broken";
                }

                @Override
                public SemanticFailureDetector create() {
                    CREATE_CALLS.incrementAndGet();
                    return null;
                }
            };
        }
    }

    static class PaymentService {
        @SemanticCircuitBreaker
        public Mono<String> fetchStatus() {
            return Mono.just(BODY);
        }

        @SemanticCircuitBreaker
        public Mono<String> healthy() {
            return Mono.just("Payment accepted");
        }
    }
}
