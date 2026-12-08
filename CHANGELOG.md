# Changelog

## 0.2.0

### Added

- A non-blocking detector SPI with adapters for TypeSafe Jev, Liquid AI,
  Cloudflare Workers AI, Microsoft Foundry, Fastino, Perplexity, OpenRouter,
  OpenAI Decisions, local Ollama decision models, custom HTTP, a heuristic, and
  a mock.
- Application-wide threshold, timeout, fail-open, and payload size settings
  under `resilience.semantic`. Legacy `typesafe.jev.*` configuration still works.
- Credential-free Java 17 and 21 CI and an opt-in Maven Central signing and
  local bundle profile.
- A runnable payment example, Maven Wrapper, source and Javadoc JARs, MIT
  license, contribution guide, and GitHub templates.

### Changed since 0.1.1

- `Flux` items are screened sequentially and keep their order. Previously they
  could be reordered, and an upstream error could drop items still being screened.
- Payloads are omitted from semantic failure exceptions by default. Retaining a
  payload requires an explicit opt-in, and provider errors expose only safe error
  details. Built-in detector clients isolate default application headers and cookies.
- With `fail-open: false`, a missing Jev key now fails startup.
- Malformed or refused provider answers are evaluation errors.
- `JevResilienceAutoConfiguration` was replaced and the aspect constructor
  changed. `JevRequest` and `JevResponse` are deprecated and unused.

## 0.1.1

- Spring WebFlux starter for semantic detection using TypeSafe Jev.
