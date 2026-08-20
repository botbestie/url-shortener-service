# AI Engineering Log

## How to read this log

This log covers two periods of work, and the two are **not evidenced the same way** — that
distinction is deliberate and load-bearing, not a formality:

- **Directly evidenced (this assessment pass).** Everything in this section happened inside
  the current Claude Code session that produced this documentation set: real test runs,
  real failures, real stack traces, real fixes, all reproducible from the diffs in this
  repository. Where this log says a test failed or a bug was found, that is because it
  actually did, in this session, and the fix that follows is the one actually applied.
- **Retrospective traceability (original build).** The entity, endpoints, security,
  caching, and rate-limiting implementation predate this documentation pass. No saved
  prompt log or session transcript for that original build was available to reconstruct
  from — only the code itself, its doc comments, and the pre-existing `README.md` narrative
  (which was itself written contemporaneously with that build, per its own closing section).
  Rows describing that period are **inferred from this evidence, not quoted from an actual
  AI session**. Where the original suggestion or rationale cannot be verified beyond "the
  code and its comments imply this reasoning," that is stated explicitly rather than
  presented as a verbatim recommendation.

See [`ai-evidence/`](ai-evidence/) for the fuller, narrative version of the directly-evidenced
entries from this pass, each in `Task / Context / AI recommendation / Engineer decision /
Accepted-Modified-Rejected / Rationale / Resulting files / Validation` form.

---

## Directly evidenced — this assessment pass

Every row below is grounded in artifacts from this assessment pass, including repository
diffs, test results, stack traces, and direct source inspection — not every row reduces to
a single runnable test; some are conclusions drawn from reading the actual code and
configuration (e.g. the HTTP-status verification in
["Collision handling"](#collision-handling--final-approach-verified-against-the-actual-implementation)
below) rather than from a test failure.

| Task | Context this session | AI suggestion | Engineer decision | Status | Validation |
|---|---|---|---|---|---|
| Gap analysis | Asked to inspect the existing implementation and identify real gaps before changing anything | Identified: `RateLimitFilter` had zero tests, no proof of actuator lockdown or deny-by-default, no analytics-authorization matrix, no proof of no-lost-updates under concurrency | Accepted — all four were real, verifiable gaps, not invented ones | Accepted | Confirmed by grepping the existing `src/test` tree before writing any new test |
| `RateLimitFilter` test coverage | Filter had no dedicated test despite handling header-setting, 429 body shape, and IP/JWT-subject keying | Add `RateLimitFilterTest` exercising the filter directly (mocked `RateLimitService`) | Accepted | Accepted | `RateLimitFilterTest` — 5 tests, all passing |
| Actuator/deny-by-default proof | `SecurityConfig` claims deny-by-default and an actuator ADMIN gate; no test proved either | Add `SecurityLockdownIntegrationTest` against a real Spring context | Accepted, with two self-corrections during validation (below) | Accepted with modification | `SecurityLockdownIntegrationTest` — 5 tests, all passing after fixes |
| Test self-correction #1 | First version of `SecurityLockdownIntegrationTest` pointed Redis at an unreachable port to isolate the security filter chain | (own suggestion, not an external one) | **Wrong for the test's purpose**: `/actuator/health` legitimately returned `503` because Redis genuinely was down — correct app behavior, wrong test setup for "is this endpoint publicly reachable" | Corrected before reporting results | Switched to a real Redis Testcontainer; rerun confirmed `200` |
| Test self-correction #2 | First version of `ShortUrlRepositoryConcurrencyIntegrationTest` submitted 50 `Runnable`s to an `ExecutorService` without capturing `Future`s | (own suggestion, not an external one) | **Wrong**: every task's exception was silently swallowed by the unchecked `Future`s; the assertion failed with `0` instead of `50` with no indication why | Corrected before reporting results | Captured `Future<Integer>` per task and called `.get()`, which surfaced the real cause (`recordClick` has no transaction of its own by design — needed `TransactionTemplate` in the test); rerun confirmed `50` |
| Real bug found via testing | `SecurityLockdownIntegrationTest`, as an admin, hit `/actuator/env` (not exposed per `management.endpoints.web.exposure.include: health`) | Expected `404`; actual result was `500` | **Confirmed via the actual stack trace**: `NoResourceFoundException` (Spring's static-resource fallback for any request that clears security but matches no controller/actuator mapping) was falling through `GlobalExceptionHandler`'s catch-all `@ExceptionHandler(Exception.class)` and being reported as a generic `500`. Affects any structurally-unmapped path reachable past security, not just actuator. | Fixed | Added `ErrorCode.NOT_FOUND` + a dedicated `@ExceptionHandler(NoResourceFoundException.class)`; `SecurityLockdownIntegrationTest` now passes |
| Client-IP trust review | Asked to inspect how anonymous rate limiting determines client identity | Found: `RateLimitFilter.clientIp()` read `X-Forwarded-For` directly and trusted it, with no reverse proxy in front of the service (`docker-compose.yml` exposes it directly) — any anonymous caller could spoof a new claimed IP per request and bypass the 30/min limit entirely | **Confirmed as a real, exploitable rate-limit bypass**, not a hypothetical | Fixed | `clientIp()` now returns `request.getRemoteAddr()` only; `RateLimitFilterTest.anonymousRequestIgnoresClientSuppliedXForwardedForHeader` proves a spoofed header no longer changes the rate-limit key |
| Async analytics semantics | Asked to verify, not assume, the exact async/transaction behavior of `ClickEventListener` | Traced the actual call path: `resolveForRedirect` is not itself `@Transactional`; `publishEvent` returns before the listener runs; the listener's `@Transactional` opens a brand-new transaction on the executor thread, not a continuation of anything | Accepted as the documented semantics, replacing an earlier, less precise "async never blocks the redirect" framing | Accepted with modification | See `docs/architecture.md`; the underlying behavior was unchanged, only the documentation's precision |
| Documentation accuracy pass (this revision) | Asked to remove unsupported absolute claims and separate evidenced from reconstructed history | Reviewed every doc file for phrases like "no races," "never blocks" (unqualified), "can't be guessed" | Accepted | Accepted | This file and its siblings under `docs/`, revised in place |
| `ownerId` exposure review | Asked to determine whether `GET /api/v1/urls/{shortCode}` (any authenticated user) should return `ownerId`, since the endpoint is deliberately wider-access than owner-only | Found: `UrlDetailsResponse` included `ownerId`, letting any authenticated user learn who created an arbitrary short link just by knowing its code — the same class of leak the endpoint's own javadoc already avoided for click stats, just missed for this field | Removed; verified low-risk first (grepped for all `ownerId` usages: one test assertion, no README dependency, no other consumer) | Fixed | Field removed from `UrlDetailsResponse`, `UrlService.getUrlDetails` updated; `UrlLifecycleIntegrationTest` updated to assert `$.ownerId` does not exist; full suite rerun green |
| Gradle wrapper compatibility | Asked to pin the wrapper to a stable Gradle 8.x release compatible with Spring Boot 3.3.4, since the wrapper pointed at Gradle 9.3.0 | Pin to `gradle-8.10.2-bin.zip` | Accepted, with a real environment issue found during validation: Gradle 8.10.2's own daemon cannot run under this machine's default JDK 25 (`Unsupported class file major version 69`) | Accepted with modification | Confirmed by actually running `./gradlew --version`/`clean test`/`build` with `JAVA_HOME` pointed at an installed JDK 21 (matching the project's own toolchain requirement) — 62 tests, 0 failures, `BUILD SUCCESSFUL` |
| Swagger/OpenAPI integration | Asked to add interactive API docs without touching controllers or the API contract | Add `springdoc-openapi-starter-webmvc-ui`, auto-discover existing `@RestController`s, add a global JWT bearer security scheme via a dedicated `OpenApiConfig` bean | Accepted, then corrected once for accuracy: the global security scheme initially made every operation show as requiring a JWT in Swagger UI, including the two genuinely public ones (`POST /api/v1/auth/token`, `GET /{shortCode}`) | Accepted with modification | Fixed with an `OperationCustomizer` bean that clears the inherited security requirement for those two handler methods specifically; proven against the live `/v3/api-docs` output, not just the customizer's own logic — `SecurityLockdownIntegrationTest.openApiSecurityMetadataMatchesSecurityConfigsActualAllowlist` |
| DTO `@Schema` example resolution | Swagger UI's "Try it out" defaulted every String field to the literal placeholder `"string"`, which fails `UrlValidationService`'s scheme check on `POST /api/v1/urls` | Per-field `@Schema(example=...)` on each `CreateUrlRequest`/`TokenRequest` record component | **Compiled correctly** (verified via reflection: the annotation was present on the field, accessor method, and constructor parameter) **but not reflected in the generated `/v3/api-docs` schema** — a real springdoc 2.6.0/swagger-core 2.2.22 limitation with Java records, not a mistake in applying the annotation | Rejected → alternative implemented | Switched to one type-level `@Schema(example = "{ ...whole JSON object... }")` per record; confirmed present in `/v3/api-docs` after the fix, both before and after a later date-value update |
| Secure AI usage policy documentation | Asked to document what AI assistance was and wasn't given access to during this assessment | Add an explicit "Secure AI Usage" section stating AI assistance was restricted to source code, synthetic/local data, and documentation, and that production secrets/credentials/customer data were not intentionally supplied | Accepted, framed explicitly as an engineering policy statement rather than forensic proof (an AI session cannot itself attest to what a human did or didn't type into it) | Accepted | This section of this file, `final-engineering-summary.md`, and a summary in `README.md`; cross-checked against the repository's own confidentiality grep (no credential-shaped strings found except the flagged local-dev JWT placeholder) |
| Engineer sign-off policy documentation | Asked to make explicit that AI output isn't accepted just because it compiles/passes tests | Document the `Requirement → ... → Engineer sign-off → Accepted change` flow and the specific high-impact change categories (auth, JWT config, schema, API contracts, transactions, concurrency, cache consistency, rate limiting, deletes, infra/CI, sensitive logging, dependencies) that require it | Accepted | Accepted | Same three files as above; the categories listed are all things this project's own history (this table) actually touched, not a generic checklist copied in |
| Performance smoke-test setup | Asked for a lightweight local performance signal for the redirect path, preferring existing tools over new dependencies | Checked for `hey`/`wrk`/`ab` in that preference order; only `ab` was present | Accepted; initial 500-request/concurrency-10 run (as originally suggested) revealed the anonymous rate limiter (30/min) dominates a burst that size, so most of the 500 requests measured 429-rejection latency, not redirect latency | Accepted with modification | `scripts/performance-smoke-test.sh` resized to fit under the rate-limit budget for the two latency scenarios, with a third scenario added specifically to test the burst/rate-limit case honestly; real `ab` output for all three captured in [`performance-validation.md`](performance-validation.md), including the original 500/10 run's numbers (not discarded, presented with the explanation of why it was replaced) |
| Static-analysis quality gate | Asked to add one lightweight lint/static-analysis tool if it wouldn't destabilize the build | Add Checkstyle with a small, project-specific ruleset rather than Google's/Sun's full style guide | Accepted; ran `checkstyleMain` against the existing codebase before committing to the config to confirm it wasn't going to produce a wall of cosmetic failures | Accepted | `./gradlew checkstyleMain` → 0 violations against the existing codebase; wired into `check`/`build` via the standard Gradle `checkstyle` plugin lifecycle, confirmed via `--dry-run` task-graph inspection that it doesn't cause the test suite to run twice |
| CI quality-gate update | Asked to add the new static-analysis gate to CI if one exists | Insert a `Static analysis (Checkstyle)` step between "Set up Gradle" and "Run tests" in the existing workflow | Accepted | Accepted | `.github/workflows/build.yml` updated minimally (one new step, existing steps unchanged); YAML syntax validated locally (not yet observed running on a live GitHub Actions run as of this table entry) |

## Retrospective traceability — original build

The rows below describe decisions embedded in code that existed before this documentation
pass. They are inferred from the code, its comments, and the pre-existing README — **treat
the "AI suggestion" column as a reconstruction of what the surrounding code and comments
imply happened, not a quoted transcript.**

| Task | Reconstructed context | Reconstructed AI suggestion | Engineer decision | Status | Basis for this row |
|---|---|---|---|---|---|
| API design | Define the request/response contract for URL creation given an ambiguous spec | Model `CreateUrlRequest` with `url` required, `customAlias`/`expiresAt` optional; delegate scheme/host validation to a separate component | Accepted | Retrospective traceability | `CreateUrlRequest` field annotations; `UrlValidationService` javadoc explaining the separation |
| Base62 generation | Generate short codes resistant to prediction | Use `SecureRandom` over a fixed Base62 alphabet, not a counter or `Math.random()` | Accepted | Retrospective traceability | `ShortCodeGenerator` javadoc explicitly names `SecureRandom` and contrasts it with a predictable sequence |
| Collision handling | Guarantee short-code uniqueness under concurrent requests | *Reconstructed initial approach:* check `existsByShortCode()`, then `save()`. | **Rejected → safer alternative implemented.** This is a TOCTOU race: two concurrent requests can both observe "available" in the gap between the check and the write; no lock is held across that gap. | Rejected → safer alternative implemented | `ShortUrlWriter`'s javadoc explicitly describes the TOCTOU race and states the DB `UNIQUE` constraint is the actual guarantee — see the final approach below |
| Redis caching | Cache the redirect lookup without Redis becoming a second source of truth | *Reconstructed initial approach:* `spring.cache.type: redis` + `@Cacheable`/`@CacheEvict`. | **Rejected → safer alternative implemented.** The annotation model has no clean hook for "fail open silently on any Redis error" without a custom `CacheErrorHandler`, and still needs imperative active/expiry checks against cached data either way. | Rejected → safer alternative implemented | `UrlCacheService`'s javadoc explicitly frames Redis as "never the source of truth" and describes the try/catch-fallback contract; explicit code, no `@Cacheable` anywhere in the codebase |
| Rate limiting | Prevent abuse without a second Redis client with its own failure mode | Hand-written Lua `INCR`+`EXPIRE` script over the existing `RedisConnectionFactory` | Accepted | Retrospective traceability | `RateLimitService` javadoc explicitly explains the choice versus a library like Bucket4j |
| Rate limiting (serializer bug) | — | *Reconstructed:* an earlier version reused the app's JSON-configured `RedisTemplate<String, Object>` for the Lua script | The JSON serializer quoted the ARGV seconds value (`"60"` instead of `60`), breaking `EXPIRE` on every fresh key | Rejected → safer alternative implemented | `RateLimitServiceRedisIntegrationTest`'s javadoc describes this exact bug and states it was "caught only by checking the key's TTL against a live Redis" — direct textual evidence this happened, though the original session itself isn't available |
| JWT signing algorithm | — | *Reconstructed:* an earlier version used jjwt's `Keys.hmacShaKeyFor(secretBytes)` | This infers HS384 for a 55-byte secret instead of the HS256 the decoder expects — every token would fail verification | Rejected → safer alternative implemented | `JwtIssuer` javadoc explicitly documents this exact pitfall and names the fix (`SecretKeySpec` + `Jwts.SIG.HS256` on both sides) |
| JWT decoder autoconfiguration | — | *Reconstructed initial assumption:* Spring Boot autoconfigures a `JwtDecoder` from a symmetric secret property | Wrong — no such autoconfiguration path exists (only `jwk-set-uri`/`issuer-uri`/`public-key-location` are autoconfigured) | Rejected → safer alternative implemented | `JwtDecoderConfig` javadoc explicitly states this and that the bean is "built by hand" as a result |
| Analytics | Record clicks without coupling redirect latency to a database write | `ApplicationEventPublisher` + `@Async` listener on a dedicated bounded executor, atomic bulk `UPDATE` | Accepted | Retrospective traceability | `ClickRecordedEvent`/`AsyncConfig`/`ShortUrlRepository.recordClick` javadocs |
| Test strategy | Cover business logic without relying solely on H2 | Three-tier split: Mockito unit, `@WebMvcTest` security, Testcontainers integration | Accepted | Retrospective traceability | Pre-existing test suite structure itself; original README's testing section |

## Base62 short-code predictability — precise wording

Earlier drafts of this log described short codes as "can't be enumerated or guessed." That
overstates what `SecureRandom` + Base62 actually provides. The accurate framing:

> `ShortCodeGenerator` generates non-sequential, difficult-to-predict short codes using
> `SecureRandom`. This meaningfully raises the cost of guessing or enumerating a valid code
> compared to a counter or a non-cryptographic PRNG, but it is a probabilistic
> unpredictability property, not a cryptographic guarantee of unguessability.
>
> **Short codes are identifiers, not authentication secrets.** Nothing in this system relies
> on a short code being unguessable for access control — ownership and deletion are gated by
> JWT + `owner_id`, not by knowledge of the code. If a future feature ever needed a code to
> double as a capability token (e.g. an unlisted-but-accessible share link with no separate
> auth), that would need a deliberately different design (longer code, explicit expiry,
> rate-limited guessing) — not implied by the current implementation.

## Collision handling — final approach, verified against the actual implementation

```text
Generate code (SecureRandom, ShortCodeGenerator)
  → INSERT (ShortUrlWriter.insertAttempt, own REQUIRES_NEW transaction)
  → DB UNIQUE constraint (uq_short_url_short_code) is the authority, not a prior read
  → collision (DataIntegrityViolationException)?
       → yes: bounded retry (up to app.shortcode.max-generation-attempts, default 5),
              each attempt in its own isolated transaction
       → no: return the persisted row
  → retries exhausted → ShortCodeGenerationException, mapped to HTTP 500 (see below)
```

- **Pre-checking availability is not authoritative.** A read (`existsByShortCode`) and a
  later write are two separate operations with a gap between them; nothing prevents another
  transaction from writing the same code inside that gap.
- **DB uniqueness is authoritative** because it's enforced by the database itself, atomically,
  regardless of how many concurrent transactions are racing.
- **Collision retries are bounded** (`app.shortcode.max-generation-attempts`, default `5`,
  `AppProperties.ShortCode.maxGenerationAttempts`) — exhaustion is a defined failure mode
  (`ShortCodeGenerationException`), not an infinite loop or a hang. Verified directly
  against `ShortCodeGenerationException.java`: it is constructed with `ErrorCode.INTERNAL_ERROR`,
  so `GlobalExceptionHandler` returns it as **HTTP 500**, not 409 — retry exhaustion is
  treated as an operational anomaly (keyspace pressure or a generator/DB problem), not a
  client-caused conflict, and is handled through the application's standard error path
  rather than retrying indefinitely.
- **Isolated (`REQUIRES_NEW`) transactions prevent one failed insert from invalidating
  subsequent retries.** After a constraint violation, JPA marks the *current* transaction
  rollback-only; without `REQUIRES_NEW`, a retry inside that same transaction would fail
  with `UnexpectedRollbackException` at commit regardless of whether the retry itself
  would have succeeded.

Verified against `ShortUrlWriter.java`, `UrlService.insertWithGeneratedCode`, and
`UrlServiceTest.generatedCodeCollisionIsRetriedUntilSuccess` /
`exhaustingRetryAttemptsThrows` while writing this section.

## Scope of review — bounded, not absolute

An earlier draft of this log stated "no other correctness bugs or races were found." That
is a stronger claim than the review supports. Accurate framing:

> No additional correctness issues were identified within the code paths actually inspected
> and the test scenarios actually exercised in this pass (see
> [`testing-strategy.md`](testing-strategy.md) for exactly what those scenarios cover). This
> is not a claim that no other issues exist anywhere in the codebase — only that none were
> found in the scope reviewed.

## Secure AI Usage

This is stated as the engineering policy actually applied during this assessment, not as a
claim provable from repository artifacts alone (an AI assistant's own session cannot attest
to what was or wasn't typed into it by the human operating it) — framed accordingly rather
than as forensic evidence.

> AI assistance was restricted to source code, synthetic/local test data, architecture
> reasoning, documentation, and development artifacts appropriate for the assessment.
>
> Production credentials, customer data, production access tokens, private keys, production
> secrets, and proprietary production datasets were not intentionally supplied to the AI
> assistant.
>
> Application secrets remain externalized through environment variables/configuration
> (`application.yml`'s `${VAR:default}` pattern, `.env`/`.gitignore` — see
> [`risks-and-tradeoffs.md`](risks-and-tradeoffs.md)) rather than embedded in prompts or
> committed source code.
>
> AI-generated changes were treated as candidate engineering output, not trusted output.
> Changes were reviewed and validated before acceptance — see "Engineer Approval and Human
> Sign-Off" below for the process this actually followed in this session.

What the repository *does* support this with: no `.env` file, no `application-secrets.yml`,
and no credential-shaped string is present anywhere in this repository (verified by the
confidentiality grep in this pass — see
[`final-engineering-summary.md`](final-engineering-summary.md)); the only secret-shaped value
committed anywhere is the explicitly-flagged, non-production local-dev JWT placeholder in
`application.yml`, which `JwtDecoderConfig` now refuses to run past a minimum-length check on
and warns loudly about if left unchanged (see the JWT rows earlier in this log).

## Engineer Approval and Human Sign-Off

AI-generated or AI-assisted changes are not treated as accepted merely because they compile,
pass a unit test, or look syntactically correct. Every change in this repository — across all
engineering-assessment passes — went through:

```text
Requirement
  → Engineer analysis
  → Task definition
  → AI assistance
  → Candidate change
  → Automated validation
  → Security/risk review
  → Engineer sign-off
  → Accepted change
```

**"Automated validation"** is `./gradlew clean test` and `./gradlew build` actually run and
actually observed to pass before any change in this log is described as fixed or complete —
never claimed without running, per the standing instruction that shaped every pass in this
project (see the self-corrections in [`ai-evidence/05-test-debugging.md`](ai-evidence/05-test-debugging.md)
for two concrete cases where that discipline caught a wrong test before it was reported as
green).

**"Security/risk review" and "Engineer sign-off"** are the human-in-the-loop steps that
automated validation cannot substitute for. The following categories of change specifically
require explicit engineer review beyond "it compiled and tests passed," because a passing
test suite does not, by construction, prove these properties:

- Authentication/authorization (`SecurityConfig`, `JwtAuthConverter`, ownership checks)
- JWT/security configuration (`JwtIssuer`, `JwtDecoderConfig`, secret handling)
- Database schema changes (Flyway migrations)
- Public API contract changes (request/response DTOs, status codes, error shapes)
- Transaction boundaries (`REQUIRES_NEW` isolation, what is and isn't atomic)
- Concurrency behavior (the short-code collision retry loop, click-count updates)
- Cache consistency (Redis fail-open behavior, the soft-delete/eviction race window)
- Rate limiting (fail-open policy, client-IP identity)
- Destructive/delete behavior (soft-delete semantics, what "deleted" actually means)
- Infrastructure/configuration affecting availability (Gradle/JDK version, CI workflow)
- Sensitive logging (JWT/secret redaction, what `GlobalExceptionHandler` does and doesn't
  expose to clients)
- Dependency/security changes (adding `springdoc-openapi`, pinning the Gradle wrapper)

Every one of these categories was in fact touched during this project's engineering-assessment
passes (see the rest of this log), and each was reasoned about explicitly rather than accepted
on the strength of a green build alone — e.g. the client-IP trust fix, the JWT issuer
validator, and the `ownerId` exposure removal were all judgment calls about what a passing
test suite could *not* tell you was safe.

> The engineer retains final responsibility for correctness, maintainability, security, and
> production-readiness decisions. AI does not approve its own changes — every "Accepted,"
> "Accepted with modification," and "Rejected" verdict in this log's tables is an engineering
> decision, not an AI self-assessment.
