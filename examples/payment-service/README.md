# Payment service: go/no-go check before enabling a breaker

The [quick start](../../README.md#five-minute-quick-start) shows which HTTP statuses to expect from the demo. That alone does not tell you whether your own detector rules are ready: a build can be green while the default detector still flags a healthy response and misses an outage. This guide connects the two executable examples in this directory so you can make that call before a breaker starts rejecting real traffic.

Run both tests from the repository root with JDK 17 or 21. No provider key and no running server are needed.

```bash
./mvnw -f examples/payment-service/pom.xml -Dtest=HeuristicFixturesTest,PaymentCircuitBreakerTest test
```

## 1. Compare the defaults with your rules

[HeuristicFixturesTest](src/test/java/ai/jev/examples/payment/HeuristicFixturesTest.java) runs the same six synthetic fixtures through two rule sets: the built-in heuristic defaults and a small custom set (`SERVICE_OFFLINE` and `under maintenance`). Each fixture carries the outcome you expect, and the test collects the names that land on the wrong side as false positives (healthy responses flagged as failures) and false negatives (failures the detector missed).

The test passes, but not because the defaults are clean. Its assertions pin the exact mismatch lists, so a green run means "the known mismatches are unchanged", not "there are none":

| Rule set | False positives | False negatives |
| --- | --- | --- |
| Built-in defaults | `healthy message` | `vendor outage` |
| Custom rules | none | none |

Both default mismatches follow from what the default patterns match. They look for the words `error`, `exception` or `failed` (unless the word is a JSON key with an empty value, which is why `{"error":null}` passes), the phrase `under maintenance`, and stack-trace lines. So `{"message":"No error detected"}` is flagged by the word `error` even though it reports health, while `{"status":"SERVICE_OFFLINE","message":"Gateway unreachable"}` contains none of the default patterns and slips through. The custom rules name this vendor's outage wording directly, so they get both fixtures right. Whether your rules are ready depends on the same exercise with your vendor's wording, not on the defaults passing here.

### Try one intentional mismatch

Add one synthetic decline to the `FIXTURES` list in `HeuristicFixturesTest`, with the message "Payment failed" and the expected failure flag set to `false` (a decline is a business outcome, not an outage):

```java
new Fixture("synthetic decline",
        "{\"status\":\"declined\",\"message\":\"Payment failed\"}", false)
```

Run the comparison on its own:

```bash
./mvnw -f examples/payment-service/pom.xml -Dtest=HeuristicFixturesTest test
```

It fails with one extra false positive, reported by fixture name:

```text
Built-in defaults false positives ==> expected: <[healthy message]> but was: <[healthy message, synthetic decline]>
```

The word `failed` matches a default pattern, so the defaults would count this decline as a semantic failure. The custom rules are unaffected. This is the signal to act on: either narrow the rules so legitimate declines do not match, or consciously accept that they will count toward the breaker. Do not just add the name to the expected list to get back to green. Revert the experiment before committing, for example with `git checkout -- examples/payment-service/src/test/java/ai/jev/examples/payment/HeuristicFixturesTest.java` if that file holds your only change.

## 2. Prove the breaker rejects, then recovers

[PaymentCircuitBreakerTest](src/test/java/ai/jev/examples/payment/PaymentCircuitBreakerTest.java) shows what happens once semantic failures reach a Resilience4j breaker. It uses its own fixtures and rules: a loopback stub serving settled, declined and maintenance payloads, the heuristic provider, and an explicit breaker window (3 calls minimum, opens at a 50% failure rate, one half-open probe). Editing the comparison in `HeuristicFixturesTest` does not reconfigure this test or the example application.

The sequence to watch:

1. The declined payment passes through and records no failure. A business decline is not an outage.
2. Two maintenance responses raise `SemanticFailureException`. That is 2 failures in 3 calls, so the breaker opens. The stub has now been called 3 times.
3. A settled request while the breaker is open raises `CallNotPermittedException`, and the stub count stays at 3. The unchanged request count is the proof that the call was rejected before reaching the downstream, not merely that it failed.
4. The test moves the breaker to half-open and sends one healthy settled probe. It succeeds, the stub count rises to 4, and the breaker closes, so normal traffic flows again. The test forces the half-open transition instead of waiting; in your application the wait duration is part of the breaker configuration you choose.

## 3. Rehearse observe-only, then enforcement

Run this rehearsal locally with JDK 17 or 21. It uses the built-in heuristic and synthetic payment endpoints only. No provider API keys, external services, or production data are required.

Observe-only mode is not in the published `0.2.0` starter, so this rehearsal uses a local build of `main`. That build has the same Maven coordinates as the published one. To keep the two apart, all three Maven commands below use a temporary local repository, `target/rehearsal-m2`. Your normal local repository, and a `0.2.0` artifact in it, stay as they are.

Run every command from the repository root, and pass the same `-Dmaven.repo.local` path each time. Without it, Maven uses the `0.2.0` artifact from your normal local repository or JitPack, which ignores `observe-only` and still enforces matches.

Install the local starter. The first run downloads all dependencies into the temporary repository:

```bash
./mvnw "-Dmaven.repo.local=$PWD/target/rehearsal-m2" install -DskipTests
```

### Observe-only mode

Start the application on loopback port 8080:

```bash
./mvnw "-Dmaven.repo.local=$PWD/target/rehearsal-m2" -f examples/payment-service/pom.xml spring-boot:run "-Dspring-boot.run.arguments=--server.address=127.0.0.1 --server.port=8080 --resilience.semantic.provider=heuristic --resilience.semantic.observe-only=true --logging.level.ai.jev.resilience.aop.ReactiveSemanticCircuitBreakerAspect=DEBUG"
```

In another terminal, call both synthetic endpoints:

```bash
curl -i http://127.0.0.1:8080/payments/demo
curl -i http://127.0.0.1:8080/payments/declined
```

Both endpoints return HTTP 200 in observe-only mode. Check the application logs for an `Observe-only` diagnostic containing `would have been rejected`.

The maintenance response should produce a heuristic match. The business-decline response should not.

A 200 response alone does not prove screening occurred. The diagnostic is the evidence that the heuristic matched while observe-only mode allowed the response.

Stop the application before switching modes.

### Enforcement mode

Restart the application with enforcement enabled:

```bash
./mvnw "-Dmaven.repo.local=$PWD/target/rehearsal-m2" -f examples/payment-service/pom.xml spring-boot:run "-Dspring-boot.run.arguments=--server.address=127.0.0.1 --server.port=8080 --resilience.semantic.provider=heuristic --resilience.semantic.observe-only=false"
```

Run the existing smoke-check script unchanged:

```bash
sh examples/payment-service/check-demo.sh 8080
```

Expected results:

| Endpoint | Expected HTTP status |
| --- | ---: |
| `/fake-downstream/payments/demo` | 200 |
| `/payments/demo` | 503 |
| `/payments/settled` | 200 |
| `/payments/declined` | 200 |

The script exits with status `0` when all checks pass.

On Windows, if `sh` is unavailable in PowerShell, run the script through Git Bash:

```powershell
& "C:\Program Files\Git\bin\bash.exe" examples/payment-service/check-demo.sh 8080
```

When you are done, `./mvnw clean` from the repository root deletes `target/`, including the temporary repository.

### Verified local rehearsal

The observe-only rehearsal returned HTTP 200 for both `/payments/demo` and `/payments/declined`. The application logged:

```text
Observe-only: ... would have been rejected (score 1.0)
```

This diagnostic was produced for the maintenance response, not the business-decline response.

In enforcement mode, the unchanged smoke-check script returned:

```text
/fake-downstream/payments/demo expected=200 actual=200
/payments/demo expected=503 actual=503
/payments/settled expected=200 actual=200
/payments/declined expected=200 actual=200
```

The script exited with status `0`.

## 4. Decision rule for a staging trial

Go to a read-only staging trial, such as a payment status lookup with [observe-only mode](../../README.md#roll-out-with-observe-only) enabled, only when all of these hold:

- Your fixtures cover your vendor's healthy responses, legitimate declines and known outage wording, and you have read the false-positive and false-negative lists rather than only the green build.
- Every unexpected decline and missed outage has been checked against the vendor's semantics (what its status, code and message fields actually mean) and either fixed in the rules or explicitly accepted.
- The breaker behavior above matches what you intend: declines do not count as failures, an open breaker rejects without calling downstream, and a healthy probe restores traffic.

Stay no-go for enforcement while any legitimate decline would count as a failure or any known outage wording is missed. Keep real payloads out of Git: fixtures should be synthetic and sanitized, with no credentials, account identifiers or customer data. Finally, do not infer general accuracy from these synthetic cases. They prove the behavior of the cases you listed, nothing more; the staging trial is where you learn how the rules meet real response shapes before enforcement.