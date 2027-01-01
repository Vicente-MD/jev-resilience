# Semantic Resilience (jev-resilience)

[![Java 17+](https://img.shields.io/badge/Java-17%2B-blue.svg)](https://www.oracle.com/java/)
[![Spring Boot 3.x](https://img.shields.io/badge/Spring%20Boot-3.x-brightgreen.svg)](https://spring.io/projects/spring-boot)
[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)

A Spring Boot 3 starter for Java 17+ and Spring WebFlux. It detects
**silent failures** in successfully emitted response bodies and turns them into
reactive errors your application can handle or count with Resilience4j.
Model providers answer a single typed yes/no question with a probability of a
silent failure. You can also run the starter with a local heuristic or mock.

Pair the detector with Resilience4j to stop calls to a failing dependency.

[Try the payment demo without an API key](#five-minute-quick-start) ·
[Documentation](https://semantic-resilience.vicentemd.com.br/en/) ·
[Share demo feedback](https://github.com/Vicente-MD/jev-resilience/discussions/1) ·
[Find a first contribution](https://github.com/Vicente-MD/jev-resilience/contribute)

| | What your application sees |
| --- | --- |
| Before | The payment API returns `200 OK` with `{"status":"error","message":"Payment system under maintenance"}`. WebClient emits the body as a normal result. |
| After | An annotated service screens the body. A positive verdict above the threshold emits `SemanticFailureException`. The caller can return `503 Service Unavailable`, and a surrounding circuit breaker can count the failure. |

The project is [MIT licensed](LICENSE) and free for commercial use,
modification, and redistribution under the MIT terms. Keep the copyright and
license notices in copies or substantial portions of the software.

## Spring Boot compatibility

The full test suite runs against Spring Boot 3.5 on Java 17 and 21.
Spring Boot 4.0.10 and 4.2.0 WebFlux consumers passed the payment smoke test with
`org.springframework.boot:spring-boot-jackson2` and
`org.springframework.boot:spring-boot-starter-webclient` on the classpath and
`spring.http.codecs.preferred-json-mapper=jackson2`. Spring Boot 4 uses Jackson 3
by default, so this release requires the deprecated compatibility module on
Boot 4. The smoke test covered the annotation and a stubbed HTTP decision
provider. Resilience4j's Boot integration is tested on Boot 3.
[Spring Boot JSON compatibility](https://docs.spring.io/spring-boot/reference/features/json.html)

## Five-minute quick start

Clone the repository and run the payment demo with JDK 17 or later. The example
downloads the published starter from JitPack and uses a local heuristic.

```bash
git clone https://github.com/Vicente-MD/jev-resilience.git
cd jev-resilience
./mvnw -f examples/payment-service/pom.xml spring-boot:run
```

> **Version note:** The published `0.2.0` starter has no observe-only mode and no
> screening metrics. It ignores `resilience.semantic.observe-only=true` and still
> enforces matches. Both features need a local build of `main`, which has the same
> Maven version. The [observe-only rehearsal](examples/payment-service/README.md#3-rehearse-observe-only-then-enforcement)
> shows how to run that build without replacing your `0.2.0` artifact.

From the repository root in a second terminal, run the demo check.

```bash
sh examples/payment-service/check-demo.sh
```

It reports the expected and actual HTTP status for each of the four routes and
exits with status 1 if any request fails or returns an unexpected status.
To inspect the response headers and bodies, run these commands.

```bash
curl -i http://127.0.0.1:8080/fake-downstream/payments/demo
curl -i http://127.0.0.1:8080/payments/settled
curl -i http://127.0.0.1:8080/payments/declined
curl -i http://127.0.0.1:8080/payments/demo
```

The simulated downstream returns HTTP 200 with a maintenance message. Both
/payments/settled and /payments/declined return HTTP 200. A limit decline is a
valid business outcome. Only /payments/demo maps the maintenance failure to HTTP
503. The settings are in the example's
     [application.yml](examples/payment-service/src/main/resources/application.yml).

The [JUnit 5 example](examples/payment-service/src/test/java/ai/jev/examples/payment/PaymentServiceTest.java)
uses a loopback stub and the local heuristic to check three HTTP 200 responses.
Settlement and a limit decline reach the caller as response bodies. A maintenance
error raises `SemanticFailureException`. Run the test from the repository root
with JDK 17 or later.

```bash
./mvnw -f examples/payment-service/pom.xml test
```

Before enabling a breaker on your own rules, run the
[payment-service go/no-go check](examples/payment-service/README.md). It
connects the detector comparison and breaker examples in that directory and
shows why a green build can still hide a false alarm and a missed outage.

To try changes to the starter itself, run `./mvnw install` before starting the
example. Maven will use your locally installed build when the versions match.

If port 8080 is taken, start the demo on another port and pass that port to the
check script. Use the same port in all four manual `curl` commands.

```bash
./mvnw -f examples/payment-service/pom.xml spring-boot:run -Dspring-boot.run.arguments=--server.port=18080
```

```bash
sh examples/payment-service/check-demo.sh 18080
```

To try a real model for free, run a decision model with
[Ollama](https://docs.ollama.com/capabilities/decision) 0.35 or later and start
the demo with it:

```bash
ollama pull nimble
```

```bash
./mvnw -f examples/payment-service/pom.xml spring-boot:run -Dspring-boot.run.arguments=--resilience.semantic.provider=ollama
```

### Troubleshooting checklist

If a response passes through when you expect screening, or a valid payment
outcome is rejected, check the following.

- **Responses pass through without screening:** Check `resilience.semantic.provider`. For the keyless demo, explicitly set it to `heuristic`. The default `jev` provider requires an API key; without one, the default fail-open configuration logs a startup warning and passes responses through unscreened.

- **The annotation appears to have no effect:** Ensure the annotated public `Mono` or `Flux` method is called through its Spring proxy from another bean. Self-invocation within the same bean bypasses Spring AOP.

- **Detector timeouts versus semantic failures:** A `SemanticFailureException` indicates that the detector identified a failure above the configured threshold. A timeout or provider error is an evaluation error, not a semantic failure. With `fail-open: true` (the default), the original item passes through when evaluation fails. Set `fail-open: false` to emit `SemanticEvaluationException` instead. See [Count failures with Resilience4j](#count-failures-with-resilience4j) and [Configuration reference](#configuration-reference) for details.

- **A maintenance response returns 200 instead of 503:** The payload may be
  bigger than `resilience.semantic.max-payload-size`, so it is skipped before
  the detector ever sees it and fail-open passes it through. That 200 says
  nothing about the verdict. To see it happen, start the demo with a tiny
  limit and run the smoke check in a second terminal:

  ```bash
  ./mvnw -f examples/payment-service/pom.xml spring-boot:run -Dspring-boot.run.arguments=--resilience.semantic.max-payload-size=48B
  sh examples/payment-service/check-demo.sh
  ```

  `/payments/demo` now returns `200` instead of the expected `503`, the script
  exits with code `1`, and the demo log warns that semantic evaluation was
  unavailable (`PayloadTooLargeException`) and the response passed through
  unscreened. Stop the demo, restart it without the override and run the check
  again: `/payments/demo` is back to `503` and the script exits with code `0`.
  If your real payloads hit this, raise the limit — see `max-payload-size` in
  the [configuration reference](#configuration-reference); it counts UTF-8
  bytes of the serialized payload.

**Verify the keyless payment demo:** Start the demo with the heuristic
provider, then run `sh examples/payment-service/check-demo.sh` in a second
terminal. Compare the results for all four routes with the expected statuses
below. If either `/payments/settled` or `/payments/declined` returns HTTP 503,
check that the demo is using the heuristic provider.

| Endpoint | Expected HTTP status | Result |
| --- | --- | --- |
| `/fake-downstream/payments/demo` | `200 OK` | Returns a maintenance error payload. |
| `/payments/settled` | `200 OK` | Returns the settled payment payload. |
| `/payments/declined` | `200 OK` | Returns the business decline (`LIMIT_EXCEEDED`) payload. |
| `/payments/demo` | `503 Service Unavailable` | Semantic failure is detected and mapped to HTTP 503. |

These results were verified locally using the keyless heuristic configuration.

### Add it to your app

Add the JitPack repository and the published `0.2.0` dependency to your POM.

```xml
<repositories>
    <repository>
        <id>jitpack.io</id>
        <url>https://jitpack.io</url>
    </repository>
</repositories>

<dependencies>
    <dependency>
        <groupId>com.github.vicente-md</groupId>
        <artifactId>jev-resilience</artifactId>
        <version>0.2.0</version>
    </dependency>
</dependencies>
```

For Gradle Kotlin DSL, add this to your Spring Boot WebFlux app's
`build.gradle.kts`. The content filter sends only this starter's group to
JitPack; other dependencies keep using your usual repositories.

```kotlin
repositories {
    mavenCentral()
    maven("https://jitpack.io") {
        content {
            includeGroup("com.github.vicente-md")
        }
    }
}

dependencies {
    implementation("com.github.vicente-md:jev-resilience:0.2.0")
}
```

Select a provider in `application.yml`. The default provider is Jev. Without a
Jev key, the default fail-open setup logs a startup warning and passes responses
through unscreened. Start locally with the heuristic to screen without a key.

```yaml
resilience:
  semantic:
    provider: heuristic
    threshold: 0.85
    fail-open: true
```

To check the local setup, have an annotated Spring bean emit a synthetic
`Payment system under maintenance` response. With the heuristic provider,
the publisher emits `SemanticFailureException` instead of passing that
response downstream. No provider key or external call is needed.

Annotate a Spring bean's public reactive method, then call it through its
Spring proxy from another bean:

```java
import ai.jev.resilience.annotation.SemanticCircuitBreaker;

@SemanticCircuitBreaker
public Mono<String> fetchStatus(String paymentId) {
    return webClient.get()
            .uri("/payments/{id}/status", paymentId)
            .retrieve()
            .bodyToMono(String.class);
}
```

The aspect screens each emitted item from a `Mono` or `Flux`. It passes
strings directly and JSON-serializes other values. If Jackson cannot serialize
a value, the item is not screened: it follows the evaluation-error policy
without calling the detector, and `toString()` is never sent, since it can hold
fields the JSON form leaves out. The aspect sees the emitted value, so use a raw
string or a DTO that retains the fields you want screened. To screen text
Jackson cannot produce, return the safe string you intend to screen.
`Flux` items are screened one at a time and keep their order, so each item adds
one detector round trip. A detected failure ends the stream and cancels the source. If the upstream
fails while an item is being screened, the item is screened before propagating
the upstream error. Cancelling the subscription cancels the active evaluation.
Self-invocation bypasses Spring AOP.

### Count failures with Resilience4j

With `resilience4j-spring-boot3` and `resilience4j-reactor`, put both
annotations on the method. With Resilience4j's default aspect order, the
semantic check runs inside the breaker.

```java
@CircuitBreaker(name = "payments")
@SemanticCircuitBreaker
public Mono<String> fetchStatus(String paymentId) { /* ... */ }
```

For the programmatic API, use `resilience4j-circuitbreaker` and
`resilience4j-reactor`, apply the breaker outside the annotated service and
handle the fallback after the breaker has observed the result.

```java
import ai.jev.resilience.exception.SemanticEvaluationException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.reactor.circuitbreaker.operator.CircuitBreakerOperator;

var breaker = CircuitBreaker.of("payments", CircuitBreakerConfig.custom()
        .ignoreExceptions(SemanticEvaluationException.class)
        .build());

// Apply per call using the same breaker instance.
return paymentService.fetchStatus(id).transformDeferred(CircuitBreakerOperator.of(breaker));
```

Resilience4j records `SemanticFailureException` and downstream errors with its
default failure predicate. Include the semantic exception if you configure a
`recordExceptions` allowlist. With fail-open enabled, a detector outage passes
the original item through. If you disable fail-open, keep the
`SemanticEvaluationException` exclusion shown above so provider errors stay
out of the failure-rate calculation. A surrounding breaker measures the
entire call, including detection latency, so account for the evaluation
timeout when enabling slow-call tripping.
[Resilience4j Reactor examples](https://resilience4j.readme.io/docs/examples-1)

### Measure screening with Micrometer

When `micrometer-core` is on the classpath and the application has a single
(or `@Primary`) `MeterRegistry` bean, for example through Spring Boot Actuator,
every screening decision is recorded on one timer,
`jev.resilience.screening.decisions`, so you get both a count and a duration.
Its only tag is `outcome`:

| `outcome` | Meaning |
|---|---|
| `passed` | Screened; the verdict was negative or at or below the threshold (a score of 0 counts here) |
| `matched` | Screened; the verdict was a failure above the threshold |
| `error` | The detector failed, timed out or returned no verdict (counted once under either `fail-open` setting) |
| `skipped_oversize` | Not screened because the item exceeds `max-payload-size` |
| `inactive` | Screening is not active (Jev without an API key), so the item passed through unscreened |

The duration runs from the start of an item's screening to its decision and
excludes time spent downstream. No payloads, exception text, method arguments,
URLs, IDs or verdict reasons are recorded. Empty publishers and upstream
errors record nothing. Without Micrometer, without a registry, or with several
registries and no primary, metrics are off and nothing else changes. If the
timer cannot be registered (for example because another meter already uses the
name), startup continues without metrics and a warning is logged, and a
failing registry never changes the result.

"No matches" and "no screening" look the same to callers, but not in the
metrics. With the Prometheus registry (with `fail-open`, `error` and
`skipped_oversize` items pass through unscreened; with `fail-open: false` they
are rejected instead, and `inactive` only occurs with `fail-open`):

```promql
# Items screened and found healthy
sum(rate(jev_resilience_screening_decisions_seconds_count{outcome="passed"}[5m]))

# Decisions without a usable verdict: alert if this is above zero
sum(rate(jev_resilience_screening_decisions_seconds_count{outcome=~"inactive|error|skipped_oversize"}[5m]))
```

### Roll out with observe-only

Turning enforcement on straight away can reject legitimate outcomes. With the
default heuristic, a business decline such as
`{"code":"LIMIT_EXCEEDED","message":"Payment failed"}` scores 1.0 because of the
word `failed`, so every declined payment would count as a semantic failure.
`fail-open` does not help here: it only covers evaluation problems and still
enforces a positive verdict. Observe-only lets you measure first:

```yaml
resilience:
  semantic:
    provider: heuristic
    observe-only: true
```

In observe-only mode the same detector, threshold and `max-payload-size` apply,
and every decision is recorded as usual, but the original item is always
emitted. An item that enforcement would reject is recorded as `matched` and
logged at debug level with the operation and score only. Response bodies are
never logged. Because no `SemanticFailureException` is raised, a surrounding
Resilience4j breaker records no failures. Detector errors, timeouts and
oversized items are still recorded as `error` and `skipped_oversize`, separate
from verdicts. Observe-only requires `fail-open: true`; combining it with
`fail-open: false` fails startup.

Suggested rollout:

1. Start with a read-only staging integration, such as a payment status
   lookup, not a call that moves money.
2. Enable `observe-only: true` and watch the `matched` rate. Without
   Micrometer, enable debug logging for
   `ai.jev.resilience.aop.ReactiveSemanticCircuitBreakerAspect` instead.

   ```promql
   # Items that enforcement would reject
   sum(rate(jev_resilience_screening_decisions_seconds_count{outcome="matched"}[5m]))
   ```

3. If legitimate outcomes show up as `matched`, adjust the heuristic patterns
   or the threshold and keep observing.
4. When `matched` covers only responses you want rejected, set
   `observe-only: false` to enforce.

To roll back, set `observe-only: true` again. Nothing else changes.

Observation is not free. Every item is still evaluated, so detection latency is
added to each call and can push calls over a slow-call threshold on a
surrounding breaker. With a remote provider, response data is still sent to
that provider in observe-only mode.

## Providers

Choose `resilience.semantic.provider` and put credentials and model settings under
`resilience.semantic.providers.<id>`.

Every model integration here calls a dedicated **decision endpoint** that returns
the probability as a typed field. The starter never prompts a chat model to write
a number.

Provider contracts were checked against official documentation on December 8,
2026. HTTP integration tests use local stubs, including for Ollama.

Prices are published USD rates per million input tokens on that date. The listed
direct models have no output charge. Check current pricing, quotas, and terms
with the provider.

| Provider ID | Default model and supported options | Probability | Published input price | Required settings besides provider ID |
| --- | --- | --- | --- | --- |
| `jev` (default) | `jev-latest`, currently `jev-1.14.0`. Pin `jev-1.14.0` or `jev-1.13.0` for repeatable model selection. | Noul | $0.042 | TypeSafe key for inference. [Models and pricing](https://docs.typesafe.ai/models) |
| `liquid` | `d1.2` or `d1.2-ultra` | Noul | $0.02 / $0.042 | Liquid API key. [API examples](https://docs.liquid.ai/lfm/models/d1) · [Pricing](https://docs.liquid.ai/lfm/models/decision-models) |
| `cloudflare` | `@cf/cloudflare/clef-flash`, `@cf/cloudflare/clef`, or another `clef*` ID such as `clef-omni` | Noul in Workers AI `result` | $0.038 / $0.240 / $0.150 (omni), with a daily free allocation | Workers AI token and `account-id`. [Flash](https://developers.cloudflare.com/workers-ai/models/clef-flash/) · [Clef](https://developers.cloudflare.com/workers-ai/models/clef/) · [Omni](https://developers.cloudflare.com/workers-ai/models/clef-omni/) · [Pricing](https://developers.cloudflare.com/workers-ai/platform/pricing/) |
| `microsoft` | Deploy `Microsoft-Decision-1.1` in Foundry. Set `model` to the deployment name. | Noul | $0.042 Global Standard, $0.046 US or $0.050 EU/APAC Data Zone | Foundry resource key, resource `base-url`, and deployment name. [Foundry API](https://learn.microsoft.com/en-us/azure/foundry/foundry-models/how-to/use-foundry-models-microsoft-decision) · [Availability and pricing](https://commandline.microsoft.com/microsoft-decision-model-ga/) |
| `fastino` | `fastino/GLiDE` | Noul. GLiDE's separate `confidence` field is certainty in the chosen label and can be high for a healthy body. | $0.04 | Fastino API key. [API and pricing](https://docs.fastino.ai/inference/systemone) · [Noul](https://docs.fastino.ai/concepts/glide-noul) |
| `perplexity` | `pplx-decider-flash-v1.3` or `pplx-decider-v1.3`. The API also documents v1.2 IDs and moving aliases. | Noul | $0.01 / $0.02 | Perplexity API key. [API and pricing](https://docs.perplexity.ai/api-reference/decisions-post) · [Noul example](https://docs.perplexity.ai/docs/decisions/quickstart) |
| `openai` | `gpt-6-luna` via Decisions | Named predicate `probability` | $0.10 uncached | OpenAI API key. [API contract](https://developers.openai.com/api/reference/resources/decisions/methods/create) · [Guide](https://developers.openai.com/api/docs/guides/decisions) · [Availability and pricing](https://openai.com/index/decisions-api/) |
| `openrouter` | `typesafe/jev-1.14` or another Decisions catalog ID supporting Noul, such as `liquid/d1.2` | Noul | Model-specific. Default $0.042 in, $0 out. | OpenRouter API key. [Decisions API](https://openrouter.ai/docs/guides/features/decisions) · [Default model pricing](https://openrouter.ai/typesafe/jev-1.14) |
| `ollama` | `nimble` by default, or another [local decision model](https://docs.ollama.com/capabilities/decision) | Noul | No inference charges (your hardware) | Ollama 0.35+ running locally. [API](https://docs.ollama.com/api/systemone) |
| `custom` | Your classifier's JSON HTTP endpoint | Your failure score and optional failure flag | Service-specific | Endpoint, request/response mapping and any required key. Mocked HTTP contract. |
| `heuristic` | Local regex patterns | Binary marker | No inference charges | None. Local tests. |
| `mock` | Fixed score. Zero acts as a no-op. | Configured test value | No inference charges | None. Local tests. |

### Probability and limitations

A high score always favors **failure**. The decision asks whether the downstream
payload is a silent failure, and the System One adapters read `answers.<question>.noul`
as P(yes). OpenAI returns the same polarity through `answers[0].probability` for
the matching predicate. The application owns the threshold. A Noul probability
of zero is a valid healthy verdict. Refusals, non-success HTTP statuses, and
invalid or missing probabilities follow the evaluation-error policy.

- **Fastino** receives `"store": false` on every request. Fastino still records
  billing and usage metadata. [Fastino retention](https://docs.fastino.ai/inference/systemone#keep-a-request-out-of-storage)
- **Cloudflare** can truncate long text to fit the model's context. [Clef Flash limits](https://developers.cloudflare.com/workers-ai/models/clef-flash/)
- **Ollama** local inference requires a local decision model. A `:cloud` model
  uses hosted inference even when the server address is local. [Ollama System One](https://docs.ollama.com/api/systemone)

Probabilities can have different calibration across providers and model versions.
Tune the threshold on labeled downstream payloads and measure latency for your
request sizes and region. Heuristic and mock scores are deterministic. For custom
HTTP, map a score that increases with likelihood of failure and, when available,
a flag whose `true` value means failure.

The starter sends one text state and one binary question per emitted item.
A body can contain text that tries to steer the model's verdict, so do not use
this as a security control. It uses Cloudflare's direct Workers AI REST endpoint, Microsoft Foundry's key
authentication, and OpenRouter's documented alpha Decisions path. Perplexity
runs without web grounding. Results are subject to provider context and rate
limits. Cloudflare documents text truncation when its context budget is exceeded.
Remote detectors send the screened body to the selected service, including the
gateway and its chosen upstream when using OpenRouter. Use a local provider or
screen a redacted payload when the body contains data you cannot share. Retention
and training policies differ by provider; check them before sending real data.
The built-in detector clients clear the application's default WebClient headers
and cookies before applying provider credentials. Custom WebClient filters and
wire logging can still see the request.
Evaluation exceptions expose the error type or HTTP status, without carrying the
original provider exception. `SemanticFailureException.getPayloadSnippet()`
returns `null` by default. If enabled, it returns the complete screened body,
which can contain sensitive data.

## Configuration reference

### Shared settings

| Property under `resilience.semantic` | Default | Behavior |
| --- | --- | --- |
| `provider` | `jev` | Selects a built-in or registered SPI ID. Unknown or duplicate IDs fail startup. |
| `threshold` | `0.85` | From 0 to 1. A failure flag and score strictly greater than this threshold are both required. `@SemanticCircuitBreaker(confidenceThreshold = …)` overrides it for one method. |
| `fail-open` | `true` | Passes the original item through on timeout, provider error, or missing or invalid verdict, and logs a warning at most once a minute. With `false`, emits `SemanticEvaluationException`. |
| `timeout` | `750ms` (`5s` for `ollama`) | Positive per-item duration. A timeout follows the evaluation-error policy. |
| `max-payload-size` | `32KB` | Maximum UTF-8 size of one serialized payload, before provider-specific JSON wrapping. Oversized items follow the evaluation-error policy without calling the detector. Set `0B` to disable the limit. |
| `include-payload-in-exception` | `false` | Retain the complete screened value in `SemanticFailureException.getPayloadSnippet()` only when explicitly enabled. |
| `observe-only` | `false` | Evaluates and records every item as usual but always emits the original item, so matches never reach a surrounding breaker. Requires `fail-open: true`. See [Roll out with observe-only](#roll-out-with-observe-only). |

### Jev

| Property under `resilience.semantic.providers.jev` | Default |
| --- | --- |
| `api-key` | Unset. Without a key, Jev screens nothing and warns at startup; with `fail-open: false`, startup fails. Configure the raw key, for example `${JEV_API_KEY:}`. |
| `base-url` | `https://api.typesafe.ai` |
| `model` | `jev-latest` |
| `timeout` | `750ms`. Used when the shared timeout is unset. |
| `question-key` | `is_silent_failure` |
| `instructions` | Asks whether the payload represents a silent failure, maintenance window, or error disguised as success. |

Jev reads `answers.<question-key>.noul` as the confidence. A positive score is
eligible for the threshold check. [TypeSafe System One documentation](https://docs.typesafe.ai/introduction)

**Migrating from 0.1.1.** Each `typesafe.jev.*` setting still works, including
`typesafe.jev.api-key: ${TYPESAFE_API_KEY:}`. The corresponding new Jev setting
takes precedence when supplied. A blank new key falls back to the legacy key. The shared timeout takes precedence over both
Jev timeout keys. A bare `@SemanticCircuitBreaker` uses the application
threshold, which is still `0.85` unless you change it; explicit annotation
values behave as before. The `JevEvaluationService` bean and its direct
`evaluateSilentFailure` API remain available when Jev is selected and a key
is configured.

When upgrading, check sequential `Flux` evaluation and the default size limit.
If you consume `getPayloadSnippet()`, enable payload retention only if your
application needs it. Update any explicit exclusion of the old
`JevResilienceAutoConfiguration` and any direct construction of the aspect.

### Hosted endpoint configuration

For all hosted providers, `api-key` is the raw credential. Only the selected
provider needs credentials. Jev with no key passes items through. Other selected
hosted providers require a key at startup. `ollama` needs none. The `model` setting overrides the
default in the comparison table. Foundry requires a deployment name.

| Provider | Default `base-url` | Path appended by the starter | Authentication |
| --- | --- | --- | --- |
| `jev` | `https://api.typesafe.ai` | `/v1/systemone` | Bearer |
| `liquid` | `https://api.liquid.ai` | `/decisions/v1/systemone` | Bearer |
| `cloudflare` | `https://api.cloudflare.com` | `/client/v4/accounts/{account-id}/ai/run/{model}` | Workers AI Bearer token |
| `microsoft` | Set your Foundry resource root, for example from `AZURE_FOUNDRY_ENDPOINT` | `/providers/microsoft/v1/systemone` | `api-key` |
| `fastino` | `https://api.fastino.ai` | `/v1/systemone` | `X-API-Key` |
| `perplexity` | `https://api.perplexity.ai` | `/v1/decisions` | Bearer |
| `openai` | `https://api.openai.com/v1` | `/decisions` | Bearer |
| `openrouter` | `https://openrouter.ai` | `/api/alpha/decisions` | Bearer |
| `ollama` | `http://localhost:11434` | `/v1/systemone` | None, or Bearer if `api-key` is set |

Cloudflare expects the full catalog model ID in the URL and the short model name
in the JSON body. Set `model` to the full ID and the adapter supplies both.
[Cloudflare Workers AI REST](https://developers.cloudflare.com/workers-ai/get-started/rest-api/)

For example, the following selects Liquid's faster model. The
[bundled YAML](src/main/resources/application-example.yml) contains a block for
each provider and defaults to the credential-free heuristic.

```yaml
resilience:
  semantic:
    provider: liquid
    providers:
      liquid:
        api-key: ${LIQUID_API_KEY:}
        model: d1.2
```

### Custom HTTP

| Property under `resilience.semantic.providers.custom` | Default |
| --- | --- |
| `base-url` | Required when selected. Full absolute endpoint URL, including path and any query. |
| `api-key` | Unset. No authentication header is added for an empty key. |
| `api-key-header` | `Authorization` |
| `api-key-prefix` | `Bearer ` for the Authorization header, empty for other headers. |
| `request-template` | `{"body":"{{responseBody}}"}` |
| `score-pointer` | `/score`. Must point to a JSON number from 0 to 1. |
| `failure-pointer` | Unset. If configured, must point to a boolean. Otherwise a positive score is eligible for the threshold check. |
| `reason-pointer` | Unset. An optional JSON Pointer to a string, which may be absent or null. |

For example, configure a service you own with its full endpoint and map
its request and response fields:

```yaml
resilience:
  semantic:
    provider: custom
    providers:
      custom:
        base-url: ${DETECTOR_ENDPOINT}
        api-key: ${DETECTOR_API_KEY:}
        api-key-header: X-Api-Key
        request-template: '{"input":{"text":"{{responseBody}}","operation":"{{operation}}"}}'
        score-pointer: /classification/score
        failure-pointer: /classification/failure
        reason-pointer: /classification/reason
```

Template placeholders must be entire JSON string values. They also work
inside arrays and nested objects. The body is substituted as a JSON
string, so quotes and newlines are escaped. The operation is the annotated
Java method signature. The example mapping expects a response like
`{"classification":{"score":0.95,"failure":true,"reason":"maintenance"}}`.
Use a provider plugin for other HTTP methods, authentication schemes, or
wire formats.

### Local providers

| Full property | Default |
| --- | --- |
| `resilience.semantic.providers.heuristic.patterns` | Case-insensitive patterns for the words `error`, `exception`, `failed` (ignored as JSON keys with empty values such as `"error": null`), the phrase `under maintenance`, and Java-style stack frames. A match scores 1, otherwise 0. This is a crude keyword check: a healthy body that mentions these words will match. Set a YAML list to replace the defaults. |
| `resilience.semantic.providers.mock.score` | `0`. Set a number from 0 to 1. |

For example, configure custom `patterns` in `application.yml` to match a vendor-specific outage marker alongside maintenance phrasing:

```yaml
resilience:
  semantic:
    provider: heuristic
    providers:
      heuristic:
        patterns:
          - "SERVICE_OFFLINE"
          - "under maintenance"
```

Setting `patterns` supplies a custom list that **replaces** the built-in defaults rather than appending to them. [HeuristicDetector](src/main/java/ai/jev/resilience/provider/HeuristicDetector.java) compiles each entry as a case-insensitive regular expression (`Pattern.CASE_INSENSITIVE | Pattern.MULTILINE`) and searches the response body text. Because entries are regular expressions, escape regex metacharacters (such as `.`, `?`, `+`, `*`, `(`, `)`, `[`, or `|`) when matching literal characters.

With the two patterns above:

- A body containing `SERVICE_OFFLINE` (for example, `{"status":"SERVICE_OFFLINE","message":"Gateway unreachable"}`) matches and raises `SemanticFailureException`.
- A legitimate business rejection such as `{"status":"declined","message":"Insufficient funds"}` matches neither pattern and passes through unflagged. (This `Insufficient funds` payload is an illustrative example, not a response separately tested in the payment demo.)

In local verification against the keyless payment demo (`{"status":"error","message":"Payment system under maintenance"}`), the fake downstream endpoint returned HTTP 200 in both runs. With both `"SERVICE_OFFLINE"` and `"under maintenance"` configured, the screened `/payments/demo` endpoint returned HTTP 503; with only `"SERVICE_OFFLINE"` configured, `/payments/demo` returned HTTP 200 for the maintenance response because the custom list replaced the default patterns.

## Add a provider

Implement `SemanticFailureDetector` with
`Mono<SemanticVerdict> evaluate(String responseBody, SemanticContext context)`.
Emit one verdict or signal an error. Map the probability of downstream failure,
with higher values indicating stronger evidence of failure. Use
`SemanticVerdict.fromScore(p)` for probability-only providers. Signal errors for
refusals, transport errors, and invalid or missing probabilities. The aspect
applies the timeout and fail-open policy. Keep detector I/O reactive. Register a
`SemanticDetectorProvider` Spring bean whose `id()` is unique and whose
`create()` returns your detector. For example, this factory plugs in an
application's existing detector:

```java
import ai.jev.resilience.detector.SemanticFailureDetector;
import ai.jev.resilience.spi.SemanticDetectorProvider;
import org.springframework.context.annotation.Bean;

@Bean
SemanticDetectorProvider internalClassifier(InternalDetector detector) {
  return new SemanticDetectorProvider() {
    @Override
    public String id() {
      return "internal";
    }

    @Override
    public SemanticFailureDetector create() {
      return detector;
    }
  };
}
```

Here `InternalDetector` is your Spring bean implementing
`SemanticFailureDetector`. Select it with
`resilience.semantic.provider=internal`. A provider shipped as a separate
starter can register the same factory from its own Spring Boot auto-configuration.

### Runnable custom provider example

The [payment example](https://github.com/Vicente-MD/jev-resilience/tree/main/examples/payment-service/src/test/java/ai/jev/examples/payment) includes a complete test-only implementation of a custom JSON provider using Jackson.

It demonstrates how to:

- Implement `SemanticFailureDetector` to parse a JSON response and classify it using vendor-specific error codes.
- Register a `SemanticDetectorProvider` as a Spring bean.
- Select the provider using `resilience.semantic.provider`.
- Verify successful responses, business declines, semantic failures, and malformed JSON through a Spring-proxied service method.

The example uses a fictional payment vendor whose response contains a `code` field. It treats `GATEWAY_UNAVAILABLE` as a semantic failure while allowing `LIMIT_EXCEEDED` to pass through, even when its message contains the word `failed`.

Adapt the JSON field (`code`) and failure-code mapping to match your vendor's response contract. The example uses synthetic responses and makes no external requests.

Run the focused example test from the repository root:

```bash
./mvnw -f examples/payment-service/pom.xml -Dtest=PaymentJsonProviderTest test
```

The public `SystemOneDetector` is available for services with a compatible Noul
contract. Supply a configured `WebClient`, request path, model and positive
question. Add an offline test for the provider's request contract and verdict mapping
when contributing it upstream.

## Contributing and releases

Run `./mvnw clean test` for credential-free unit and integration tests. See
[CONTRIBUTING.md](CONTRIBUTING.md) for setup and pull requests and
[CHANGELOG.md](CHANGELOG.md) for release changes.

`./mvnw clean verify` builds the library, sources, and Javadoc JARs. GitHub Actions
runs the suite on Java 17 and 21. JitPack uses Java 17 and the Maven Wrapper's
local install command. [JitPack build configuration](https://docs.jitpack.io/building/)

The `central-release` Maven profile signs the POM and JARs with OpenPGP and
creates `target/central-publishing/central-bundle.zip` locally. It skips upload.
Set `MAVEN_GPG_KEY` to the ASCII-armored secret signing key and, if needed,
`MAVEN_GPG_PASSPHRASE`. Then run `./mvnw -Pcentral-release clean deploy` to
prepare the bundle. Before a manual upload, confirm Central Portal ownership of
the publication group ID and verify that Central can retrieve the public signing
key. The existing JitPack coordinates are retained. If Central cannot verify the
existing group, use a separately approved coordinate such as
`io.github.vicente-md:jev-resilience` before creating the release bundle.
[Central requirements](https://central.sonatype.org/publish/requirements/) · [Register a namespace](https://central.sonatype.org/register/namespace/)
