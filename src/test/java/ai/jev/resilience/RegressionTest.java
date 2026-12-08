// SPDX-License-Identifier: MIT

package ai.jev.resilience;

import ai.jev.resilience.annotation.SemanticCircuitBreaker;
import ai.jev.resilience.exception.SemanticFailureException;
import ai.jev.resilience.exception.SemanticEvaluationException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/** Behaviour observed through the real auto-configuration and Spring proxies. */
@ExtendWith(OutputCaptureExtension.class)
class RegressionTest {
    private static final Duration WAIT = Duration.ofSeconds(10);
    private static final String HEALTHY = """
            {"answers":{"is_silent_failure":{"type":"noul","noul":0.02}}}
            """;

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(App.class);

    @Test
    void fluxKeepsItsOrderWithDifferentDetectorLatencies() throws IOException {
        try (MockWebServer server = server()) {
            // The first evaluation is the slowest one.
            server.enqueue(json(HEALTHY).setBodyDelay(400, TimeUnit.MILLISECONDS));
            server.enqueue(json(HEALTHY));
            server.enqueue(json(HEALTHY));
            liquid(server).run(context -> StepVerifier.create(context.getBean(Service.class).items())
                    .expectNext("first", "second", "third")
                    .expectComplete().verify(WAIT));
        }
    }

    @Test
    void fluxDeliversScreenedItemsBeforeAnUpstreamError() throws IOException {
        try (MockWebServer server = server()) {
            server.enqueue(json(HEALTHY).setBodyDelay(200, TimeUnit.MILLISECONDS));
            server.enqueue(json(HEALTHY));
            liquid(server).run(context -> StepVerifier.create(context.getBean(Service.class).itemsThenError())
                    .expectNext("first", "second")
                    .expectErrorMessage("downstream failed").verify(WAIT));
        }
    }

    @Test
    void explicitAnnotationThresholdWinsEvenWhenItEqualsTheDefault() {
        runner.withPropertyValues("resilience.semantic.provider=mock",
                        "resilience.semantic.providers.mock.score=0.6", "resilience.semantic.threshold=0.5")
                .run(context -> {
                    Service service = context.getBean(Service.class);
                    StepVerifier.create(service.fetch("body")).expectError(SemanticFailureException.class).verify(WAIT);
                    StepVerifier.create(service.fetchStrict("body")).expectNext("body")
                            .expectComplete().verify(WAIT);
                });
    }

    @Test
    void failureExceptionMessageDoesNotCopyThePayload() {
        var mock = runner.withPropertyValues("resilience.semantic.provider=mock",
                "resilience.semantic.providers.mock.score=0.99");
        mock.run(context -> expectSafeFailure(context.getBean(Service.class), null));
        mock.withPropertyValues("resilience.semantic.include-payload-in-exception=true")
                .run(context -> expectSafeFailure(context.getBean(Service.class), "secret-response"));
    }

    private static void expectSafeFailure(Service service, String expectedPayload) {
        StepVerifier.create(service.fetch("secret-response"))
                .expectErrorSatisfies(error -> assertThat(error).isInstanceOfSatisfying(SemanticFailureException.class,
                        failure -> {
                            assertThat(failure.getMessage()).doesNotContain("secret-response");
                            assertThat(failure.getPayloadSnippet()).isEqualTo(expectedPayload);
                        })).verify(WAIT);
    }

    @Test
    void failOpenReportsDetectorOutagesWithoutLoggingThePayload(CapturedOutput output) throws IOException {
        try (MockWebServer server = server()) {
            server.enqueue(new MockResponse().setResponseCode(401));
            liquid(server).run(context -> StepVerifier.create(context.getBean(Service.class).fetch("secret-body"))
                    .expectNext("secret-body").expectComplete().verify(WAIT));
        }
        assertThat(output.getAll()).containsPattern("WARN.*Semantic evaluation unavailable.*401")
                .doesNotContain("secret-body");
    }

    @Test
    void jevWithoutAKeyCannotSilentlyIgnoreFailClosed() {
        runner.withPropertyValues("resilience.semantic.fail-open=false")
                .run(context -> assertThat(context.getStartupFailure())
                        .hasStackTraceContaining("providers.jev.api-key is required"));
    }

    @Test
    void jevWithoutAKeyWarnsThatNothingIsScreened(CapturedOutput output) {
        runner.run(context -> assertThat(context).hasNotFailed());
        assertThat(output.getAll()).contains("responses are NOT screened");
    }

    @Test
    void blankNewJevKeyFallsBackToTheLegacyKey() throws IOException {
        try (MockWebServer server = server()) {
            server.enqueue(json(HEALTHY));
            runner.withPropertyValues("typesafe.jev.api-key=legacy-placeholder",
                            "resilience.semantic.providers.jev.api-key=",
                            "typesafe.jev.base-url=" + server.url("/"), "resilience.semantic.timeout=5s")
                    .run(context -> {
                        StepVerifier.create(context.getBean(Service.class).fetch("body"))
                                .expectNext("body").expectComplete().verify(WAIT);
                        RecordedRequest request = server.takeRequest(5, TimeUnit.SECONDS);
                        assertThat(request).isNotNull();
                        assertThat(request.getHeader("Authorization")).isEqualTo("Bearer legacy-placeholder");
                    });
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"status\":\"ok\",\"error\":null}",
            "{\"status\":\"ok\",\"error\": false,\"exception\":\"\"}",
            "{\"succeeded\":3,\"failed\":0,\"error\":[]}"})
    void heuristicAcceptsEmptyErrorFields(String body) {
        runner.withPropertyValues("resilience.semantic.provider=heuristic")
                .run(context -> StepVerifier.create(context.getBean(Service.class).fetch(body))
                        .expectNext(body).expectComplete().verify(WAIT));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"error\":\"timeout\"}",
            "{\"status\":\"failed\"}",
            "{\"failed\":10}",
            "Payment system under maintenance",
            "java.lang.IllegalStateException\n\tat com.example.Pay.run(Pay.java:10)"})
    void heuristicStillFlagsFailures(String body) {
        runner.withPropertyValues("resilience.semantic.provider=heuristic")
                .run(context -> StepVerifier.create(context.getBean(Service.class).fetch(body))
                        .expectError(SemanticFailureException.class).verify(WAIT));
    }

    @Test
    void fastinoIsAskedNotToStoreResponseBodies() throws IOException {
        try (MockWebServer server = server()) {
            server.enqueue(json(HEALTHY));
            hosted("fastino", server).run(context -> {
                StepVerifier.create(context.getBean(Service.class).fetch("body"))
                        .expectNext("body").expectComplete().verify(WAIT);
                JsonNode body = new ObjectMapper().readTree(takeRequest(server).getBody().readUtf8());
                assertThat(body.path("store").isBoolean()).isTrue();
                assertThat(body.path("store").booleanValue()).isFalse();
            });
        }
    }

    @Test
    void ollamaRunsLocallyWithoutAKey() throws IOException {
        try (MockWebServer server = server()) {
            server.enqueue(json("""
                    {"model":"nimble","answers":{"is_silent_failure":{"type":"noul","noul":0.997}},
                     "usage":{"input_tokens":54,"output_tokens":1}}
                    """));
            runner.withBean(WebClient.Builder.class, () -> WebClient.builder()
                            .defaultHeader("Authorization", "Bearer unrelated-secret")
                            .defaultHeader("X-API-Key", "other-secret")
                            .defaultCookie("session", "unrelated-session"))
                    .withPropertyValues("resilience.semantic.provider=ollama",
                            "resilience.semantic.providers.ollama.base-url=" + server.url("/"))
                    .run(context -> {
                        StepVerifier.create(context.getBean(Service.class).fetch("body"))
                                .expectError(SemanticFailureException.class).verify(WAIT);
                        RecordedRequest request = takeRequest(server);
                        assertThat(request.getPath()).isEqualTo("/v1/systemone");
                        assertThat(request.getHeader("Authorization")).isNull();
                        assertThat(request.getHeader("X-API-Key")).isNull();
                        assertThat(request.getHeader("Cookie")).isNull();
                        assertThat(new ObjectMapper().readTree(request.getBody().readUtf8()).path("model").textValue())
                                .isEqualTo("nimble");
                    });
        }
    }

    @Test
    void cloudflareAcceptsOtherClefModels() throws IOException {
        try (MockWebServer server = server()) {
            server.enqueue(json("{\"success\":true,\"errors\":[],\"messages\":[],\"result\":" + HEALTHY + "}"));
            hosted("cloudflare", server)
                    .withPropertyValues("resilience.semantic.providers.cloudflare.account-id=test-account",
                            "resilience.semantic.providers.cloudflare.model=@cf/cloudflare/clef-omni")
                    .run(context -> {
                        StepVerifier.create(context.getBean(Service.class).fetch("body"))
                                .expectNext("body").expectComplete().verify(WAIT);
                        RecordedRequest request = takeRequest(server);
                        assertThat(request.getPath()).endsWith("/ai/run/@cf/cloudflare/clef-omni");
                        assertThat(new ObjectMapper().readTree(request.getBody().readUtf8()).path("model").textValue())
                                .isEqualTo("clef-omni");
                    });
        }
    }

    @Test
    void resilience4jAnnotationOpensRejectsAndRecoversAfterSemanticFailures() {
        runner.withPropertyValues("resilience.semantic.provider=heuristic",
                        "resilience4j.circuitbreaker.instances.payments.sliding-window-size=2",
                        "resilience4j.circuitbreaker.instances.payments.minimum-number-of-calls=2",
                        "resilience4j.circuitbreaker.instances.payments.permitted-number-of-calls-in-half-open-state=2")
                .run(context -> {
                    Service service = context.getBean(Service.class);
                    var breaker = context.getBean(CircuitBreakerRegistry.class).circuitBreaker("payments");
                    assertThat(breaker.getState().name()).isEqualTo("CLOSED");
                    for (int call = 0; call < 2; call++) {
                        StepVerifier.create(service.guarded("payment failed"))
                                .expectError(SemanticFailureException.class).verify(WAIT);
                    }
                    assertThat(breaker.getState().name()).isEqualTo("OPEN");
                    StepVerifier.create(service.guarded("payment accepted"))
                            .expectError(CallNotPermittedException.class).verify(WAIT);

                    breaker.transitionToHalfOpenState();
                    assertThat(breaker.getState().name()).isEqualTo("HALF_OPEN");
                    for (int call = 0; call < 2; call++) {
                        StepVerifier.create(service.guarded("payment accepted")).expectNext("payment accepted")
                                .expectComplete().verify(WAIT);
                    }
                    assertThat(breaker.getState().name()).isEqualTo("CLOSED");
                });
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void resilience4jAnnotationKeepsDetectorOutagesOutOfFailureCounts(boolean failOpen) throws IOException {
        try (MockWebServer server = server()) {
            server.enqueue(new MockResponse().setResponseCode(503).setBody("private-provider-body"));
            liquid(server).withPropertyValues("resilience.semantic.fail-open=" + failOpen,
                            "resilience4j.circuitbreaker.instances.payments.sliding-window-size=1",
                            "resilience4j.circuitbreaker.instances.payments.minimum-number-of-calls=1",
                            "resilience4j.circuitbreaker.instances.payments.ignore-exceptions[0]="
                                    + SemanticEvaluationException.class.getName())
                    .run(context -> {
                        var result = context.getBean(Service.class).guarded("payment accepted");
                        if (failOpen) {
                            StepVerifier.create(result).expectNext("payment accepted").expectComplete().verify(WAIT);
                        } else {
                            StepVerifier.create(result).expectErrorSatisfies(error -> assertThat(error)
                                    .isExactlyInstanceOf(SemanticEvaluationException.class)
                                    .hasMessageContaining("HTTP 503").hasMessageNotContaining("private-provider-body")
                                    .hasNoCause()).verify(WAIT);
                        }
                        var breaker = context.getBean(CircuitBreakerRegistry.class).circuitBreaker("payments");
                        assertThat(breaker.getMetrics().getNumberOfFailedCalls()).isZero();
                        assertThat(breaker.getState().name()).isEqualTo("CLOSED");
                    });
        }
    }

    private static RecordedRequest takeRequest(MockWebServer server) throws InterruptedException {
        RecordedRequest request = server.takeRequest(5, TimeUnit.SECONDS);
        assertThat(request).isNotNull();
        return request;
    }

    private ApplicationContextRunner liquid(MockWebServer server) {
        return hosted("liquid", server);
    }

    private ApplicationContextRunner hosted(String provider, MockWebServer server) {
        String prefix = "resilience.semantic.providers." + provider + ".";
        return runner.withPropertyValues("resilience.semantic.provider=" + provider,
                "resilience.semantic.timeout=5s", prefix + "base-url=" + server.url("/"),
                prefix + "api-key=test-placeholder");
    }

    private static MockWebServer server() throws IOException {
        MockWebServer server = new MockWebServer();
        server.start();
        return server;
    }

    private static MockResponse json(String body) {
        return new MockResponse().setHeader("Content-Type", "application/json").setBody(body);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    static class App {
        @Bean
        Service service() {
            return new Service();
        }
    }

    static class Service {
        @SemanticCircuitBreaker
        public Mono<String> fetch(String body) {
            return Mono.just(body);
        }

        @SemanticCircuitBreaker(confidenceThreshold = 0.85)
        public Mono<String> fetchStrict(String body) {
            return Mono.just(body);
        }

        @SemanticCircuitBreaker
        public Flux<String> items() {
            return Flux.just("first", "second", "third");
        }

        @SemanticCircuitBreaker
        public Flux<String> itemsThenError() {
            return Flux.just("first", "second").concatWith(Mono.error(new IllegalStateException("downstream failed")));
        }

        @CircuitBreaker(name = "payments")
        @SemanticCircuitBreaker
        public Mono<String> guarded(String body) {
            return Mono.just(body);
        }
    }
}
