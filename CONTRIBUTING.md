# Contributing

Read the [Code of Conduct](CODE_OF_CONDUCT.md) before participating.

If you are new to the project, try the [payment demo](README.md#five-minute-quick-start)
and [share how it went](https://github.com/Vicente-MD/jev-resilience/discussions/1).
See [good first issues](https://github.com/Vicente-MD/jev-resilience/contribute)
for scoped changes you can pick up without any provider credentials.

## Set up and test

Install Git and JDK 17 or later. The Maven Wrapper downloads Maven on its first
run, and Maven resolves public build dependencies. The standard build needs no
provider accounts or API keys.

```bash
git clone https://github.com/Vicente-MD/jev-resilience.git
cd jev-resilience
./mvnw clean test
./mvnw verify
```

On Windows, use `mvnw.cmd`. Provider tests use MockWebServer and loopback HTTP.
See the [README](README.md#five-minute-quick-start) to run the payment example.

No test calls a paid API. `JevEvaluationServiceRealApiIT` is excluded from the
default build; running it explicitly with `-Dtest=JevEvaluationServiceRealApiIT`
and `TYPESAFE_API_KEY` set makes billed requests.

## Add a built-in provider

You can ship a provider without changing this repository (see
[Add a provider](README.md#add-a-provider)). To contribute one here:

1. If it speaks System One (`state` + named `noul` questions), add a component to
   `BuiltInProviderProperties` and a `systemOne(...)` bean in
   `BuiltInSemanticProvidersAutoConfiguration`. Otherwise add a
   `SemanticFailureDetector` in the `provider` package.
2. Add a case to `SemanticProvidersIntegrationTest` using the request and response
   shapes from the provider's documentation.
3. Add it to the README tables and `application-example.yml`, linking the
   documentation and stating the date you checked prices.

It should return a probability natively, not ask a chat model to write one.

## Code style

Use four-space indentation, descriptive Java names, and explicit imports.
Mark Java source with `// SPDX-License-Identifier: MIT`. Keep WebFlux paths
non-blocking. Detectors should emit one verdict or signal an error so the
starter can apply the configured timeout and fallback policy. Test new HTTP
provider contracts against a local mock server, including malformed responses.

## Open a pull request

1. Fork the repository and create a branch from `main`.
2. Add or update tests and documentation for the behavior you change.
3. Run `./mvnw clean verify` and check the diff for secrets or unrelated changes.
4. Open a pull request against `main` with the reason for the change, test
   results, and any configuration or migration impact. Link related issues.

## Report an issue

Search [existing issues](https://github.com/Vicente-MD/jev-resilience/issues).
For a new bug, share the Java, Spring Boot, starter and provider versions,
redacted configuration, a minimal payload or reproducer, and the expected and
observed outcomes. Keep credentials and sensitive response bodies out of issues.
