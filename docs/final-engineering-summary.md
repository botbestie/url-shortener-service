# Final Engineering Summary

## What was built

A production-style URL shortener: `POST /api/v1/urls` (create, authenticated, generated or
custom code), `GET /api/v1/urls/{shortCode}` (details, any authenticated user),
`DELETE /api/v1/urls/{shortCode}` (soft-delete, owner/admin), `GET /api/v1/urls/{shortCode}/analytics`
(clicks + last-accessed, owner/admin), `GET /{shortCode}` (public 302 redirect,
Redis-first/Postgres-fallback), and a demo-only `POST /api/v1/auth/token`. Backed by
PostgreSQL (Flyway-migrated, single source of truth), Redis (cache-aside + rate limiting),
stateless JWT security, async click analytics, global error handling, MDC trace
correlation, and Spring Actuator health. See [`architecture.md`](architecture.md) for the
full component/flow breakdown.

## Architecture rationale

Feature-oriented packaging, not layered; PostgreSQL as the only source of truth with Redis
strictly as a fail-open optimization layer; explicit (not annotation-driven) cache-aside
and rate-limiting code because both need custom failure handling that fights Spring's
declarative abstractions; DB-level uniqueness as the actual concurrency guarantee for
short codes, not application-level checking. Full reasoning in
[`architecture.md`](architecture.md).

## AI-assisted engineering approach

Both the original build and two subsequent assessment passes were done with Claude working
directly in the repository — real compiler, real test runner, real Docker containers, not
prompt-then-trust. [`ai-engineering-log.md`](ai-engineering-log.md) is explicit about which
entries are **directly evidenced** (reproducible from this session's diffs and test runs)
versus **retrospective traceability** (reconstructed from code comments and the pre-existing
README for the original build, where no session transcript was available) — that
distinction is stated up front rather than presenting reconstruction as a verbatim
transcript. [`ai-evidence/`](ai-evidence/) has the fuller narrative form of the
directly-evidenced entries. Bugs caught only by running tests, not by inspection: a JWT
signing-algorithm mismatch and a missing Spring Boot autoconfiguration assumption (original
build, retrospective), a `500`-instead-of-`404` error-handling gap and a rate-limit bypass
via unvalidated `X-Forwarded-For` trust (this pass, directly evidenced).

## Secure AI usage

Stated as the engineering policy applied to this assessment (an AI assistant's session
cannot itself attest to what a human did or didn't type into it, so this is a policy
statement, not forensic evidence — see
[`ai-engineering-log.md`](ai-engineering-log.md#secure-ai-usage) for the full framing):
AI assistance was restricted to source code, synthetic/local test data, architecture
reasoning, documentation, and development artifacts. Production credentials, customer data,
production access tokens, private keys, production secrets, and proprietary production
datasets were not intentionally supplied to the AI assistant. Application secrets remain
externalized through environment variables/configuration rather than embedded in prompts or
committed source code — verified in this pass by a repository-wide confidentiality grep that
found no credential-shaped strings anywhere except the explicitly-flagged, non-production
local-dev JWT placeholder in `application.yml`.

## Engineer approval and human sign-off

AI-generated or AI-assisted changes are not accepted merely because they compile, pass a
unit test, or look syntactically correct. Every change followed:

```text
Requirement → Engineer analysis → Task definition → AI assistance → Candidate change
  → Automated validation → Security/risk review → Engineer sign-off → Accepted change
```

High-impact categories — authentication/authorization, JWT/security configuration, database
schema changes, public API contract changes, transaction boundaries, concurrency behavior,
cache consistency, rate limiting, destructive/delete behavior, infrastructure/configuration
affecting availability, sensitive logging, and dependency/security changes — specifically
required engineer review beyond a green build. Full rationale and the concrete examples that
went through this process in this repository:
[`ai-engineering-log.md`](ai-engineering-log.md#engineer-approval-and-human-sign-off).

> The engineer retains final responsibility for correctness, maintainability, security, and
> production-readiness decisions. AI does not approve its own changes.

## Greenfield scenario

Core shortening/redirect capability, built from nothing. Requirement → clarification →
task decomposition → implementation → tests → validation, with AI-authored code and
engineer-owned decisions clearly separated. Full write-up:
[`greenfield-scenario.md`](greenfield-scenario.md).

## Brownfield scenario

Redis caching added to an already-correct, already-tested redirect path without changing
its external contract. Chosen over the other candidates because it required reasoning
about an existing code path's failure modes, not just adding a new one. Full write-up:
[`brownfield-scenario.md`](brownfield-scenario.md).

## Ambiguous requirement scenario

"Prevent abuse of the URL shortening service" — no rate numbers, no scope, no degraded-
dependency policy given. Documented as a set of open questions, the assumptions the
existing rate limiter actually encodes, and what would change in production. Full
write-up: [`ambiguous-scenario.md`](ambiguous-scenario.md).

## Important engineering decisions

- DB `UNIQUE` constraint + bounded, isolated (`REQUIRES_NEW`) retry for short-code
  collisions, not check-then-insert.
- Cache-aside via explicit code, not `@Cacheable`, so Redis failure handling and
  active/expiry validation against cached data could be expressed directly.
- Fail-open for both the URL cache and the rate limiter — a secondary dependency's outage
  degrades the service, it does not take it down.
- Ownership authorization in the service layer (plain Java, Mockito-testable), not
  `@PreAuthorize`, because it requires loading the resource first regardless.
- Atomic bulk `UPDATE` for click counting, bypassing optimistic locking on purpose, since
  the DB-level atomicity is what actually prevents lost updates.

## Testing and validation

66 tests across three tiers (unit / controller-security / Testcontainers integration), no
H2 anywhere — the count has grown across several engineering-assessment passes (started at
38 in the original build; see [`testing-strategy.md`](testing-strategy.md) for the full
per-class breakdown of what was added when and why). Recent additions closed real gaps found
by inspection: `RateLimitFilterTest` (previously zero coverage), `SecurityLockdownIntegrationTest`
(actuator lockdown, deny-by-default, and — most recently — OpenAPI security-metadata
accuracy), `ClickEventListenerTest`, `ShortUrlRepositoryConcurrencyIntegrationTest`.

**Actual results, most recent full run in this session** (not claimed without running):

```
./gradlew clean test          → BUILD SUCCESSFUL, 66 tests, 0 failures
./gradlew checkstyleMain      → BUILD SUCCESSFUL, 0 violations
./gradlew build               → BUILD SUCCESSFUL
```

JaCoCo coverage (informational, no threshold gate) and the full quality-gate model
(compile → static analysis → unit → integration → security tests → performance smoke →
engineer sign-off, with automated vs. human-review gates explicitly distinguished): see
[`testing-strategy.md`](testing-strategy.md#quality-gate-model).

A local performance smoke test of the redirect path (cache-warm, cache-cold-start, and a
deliberate rate-limit-burst scenario) was also run in this pass using ApacheBench —
real, captured results and an explicit "this is not a production benchmark" framing in
[`performance-validation.md`](performance-validation.md).

## Security

Deny-by-default routing (`anyRequest().denyAll()`, proven by
`SecurityLockdownIntegrationTest`), actuator locked to `ROLE_ADMIN` with only `health`
exposed, no JWT logging, safe error responses (no stack traces/exception classes reach the
client), URL-validation hardening beyond the letter of the spec (userinfo rejection,
reserved-alias denylist, self-reference rejection), and an explicitly-flagged demo-only
token endpoint (verbatim disclosure in `README.md` and `limitations.md`). Two real
vulnerabilities/bugs found and fixed across the two assessment passes:

1. Unmapped routes that cleared security were returning `500` instead of `404`
   (`NoResourceFoundException` falling through the catch-all handler).
2. `RateLimitFilter` blindly trusted a client-supplied `X-Forwarded-For` header with no
   reverse proxy in front of the service, letting any anonymous caller bypass the rate limit
   by spoofing a new claimed IP per request — fixed by keying anonymous requests off
   `request.getRemoteAddr()` only.

Also added in the second pass: JWT issuer validation on decode (previously only timestamps
were validated) and a startup guard that fails fast on an under-length HMAC secret and warns
loudly on the shipped local-dev placeholder. See
[`ai-engineering-log.md`](ai-engineering-log.md) and
[`ai-evidence/`](ai-evidence/) for the full diagnosis narratives. Full review:
[`risks-and-tradeoffs.md`](risks-and-tradeoffs.md) and
[`architecture.md`](architecture.md#authentication).

## Reliability

Redis fail-open for both caching and rate limiting (with the redirect-availability-vs-
creation-abuse-protection distinction now made explicit, not left implicit — see
[`ambiguous-scenario.md`](ambiguous-scenario.md)); async analytics decoupled from redirect
latency below executor saturation, with the precise, verified limits of that decoupling
documented as nine direct questions in
[`architecture.md`](architecture.md#analytics--precise-async-and-transaction-semantics) —
including that in-process events are non-durable (lost on a process crash before
persistence) and that `click_count` is therefore a best-effort, not an absolutely
guaranteed, count; atomic click counting proven under real concurrency; a documented,
bounded soft-delete/cache-eviction race window (concurrent stale read, and a possible
crash-before-evict leaving a stale cache entry until TTL expiry) rather than an implicit
assumption of perfect consistency; graceful shutdown; structured logging with trace
correlation.

## Risks and trade-offs

Fixed-window rate limiting (boundary-burst tolerance), single-instance Postgres/Redis in
local compose, HS256 shared-secret JWT, no persistent rate-limit fallback if Redis has a
sustained outage — all itemized with production evolution paths in
[`risks-and-tradeoffs.md`](risks-and-tradeoffs.md).

## Assumptions

Every place the original spec left something open (expiration optionality, custom-alias
collision behavior, the details-vs-analytics access split, and more) is listed with its
reasoning in [`requirements-and-assumptions.md`](requirements-and-assumptions.md), kept
separate from the requirements that were spec-mandated.

## Limitations

No external IdP, no Kafka, no Kubernetes, no malware/reputation scanning, no geo analytics,
no bot detection, no distributed tracing backend, no advanced quota management, no
persistent rate-limit fallback, no listing endpoint, no expired-row cleanup job — all
deliberate scope boundaries for a 2–3 day prototype, itemized in
[`limitations.md`](limitations.md).

## Production evolution

In rough priority order if this were taken toward production: (1) replace the demo JWT
issuer with a real IdP, (2) add Redis HA and a circuit breaker around cache/rate-limit
calls, (3) move click analytics to a durable queue (Kafka/SQS) once volume outgrows a
single JVM's executor, (4) switch rate limiting to a sliding-window/token-bucket algorithm,
(5) add a scheduled cleanup job for long-expired/inactive rows, (6) add a paginated
owner-scoped listing endpoint. None of these were added now — see
[`limitations.md`](limitations.md) for why each is deliberately out of scope today.

---

> AI assisted within bounded engineering tasks. All architectural decisions, code
> acceptance, validation, and production-readiness judgments remained engineer-owned.
