# Testing Strategy

66 tests, three tiers, zero use of H2 anywhere (the assessment explicitly called out not
relying solely on an in-memory substitute). Verified by actually running
`./gradlew clean test` in this session — see [`final-engineering-summary.md`](final-engineering-summary.md)
for the raw result.

## Tier 1 — Unit (Mockito, no Spring context)

Fast, no Docker required.

| Class | Covers |
|---|---|
| `ShortCodeGeneratorTest` | Code length, Base62 charset, distinctness across 1000 samples |
| `UrlValidationServiceTest` | Scheme allowlist, missing host, userinfo rejection, self-referential host, length, blank/malformed input |
| `UrlServiceTest` | Creation (generated code, custom alias), collision retry / retry exhaustion, duplicate-alias no-retry, redirect cache-hit/miss/fallback, inactive/expired handling, owner/non-owner/admin authorization for deactivate and analytics, zero/positive analytics access |
| `RateLimitServiceTest` | Allowed-under-limit, rejected-over-limit, fail-open on Redis exception |
| `RateLimitFilterTest` *(added this pass)* | Header setting (`X-RateLimit-Remaining`), `429` body + `Retry-After` on rejection, IP-vs-JWT-subject keying, actuator bypass; proves a client-supplied `X-Forwarded-For` header is ignored (rate-limit-bypass fix — see `ai-evidence/03-rate-limiting.md`) |
| `ClickEventListenerTest` *(added this pass)* | No exception on a normal update; no exception when 0 rows are affected (row deleted mid-flight) |

## Tier 2 — Controller/security (`@WebMvcTest` + `spring-security-test`)

Real `SecurityConfig` filter chain, mocked service layer, `JwtDecoder` is `@MockBean`-stubbed
purely to satisfy the resource-server configurer's bean wiring — `SecurityMockMvcRequestPostProcessors.jwt()`
stands in for a decoded token so these tests exercise the app's own authorization rules,
not Nimbus's JWT parsing.

| Class | Covers |
|---|---|
| `UrlControllerSecurityTest` | `POST` without JWT → 401, authenticated `POST` → 201, non-owner `DELETE` → 403, analytics without JWT → 401 *(added this pass)* |
| `RedirectControllerSecurityTest` | Public redirect works with no `Authorization` header, through the real filter chain |

## Tier 3 — Integration (Testcontainers, real Postgres, real Redis where relevant)

| Class | Covers |
|---|---|
| `UrlLifecycleIntegrationTest` | Full create → zero-click analytics check *(added this pass)* → redirect (cache miss then cache hit) → analytics → delete → post-delete 404, through a genuinely signed JWT and real Redis |
| `RedisFallbackIntegrationTest` | Redis pointed at an unreachable port; create+redirect still work end-to-end via Postgres alone |
| `RateLimitServiceRedisIntegrationTest` | Real-Redis proof of the fixed-window counter and TTL behavior — this is the test that originally caught the JSON-serializer/Lua-ARGV bug a mocked `RedisTemplate` could not have caught |
| `SecurityLockdownIntegrationTest` *(added this pass)* | `/actuator/health` public; non-health actuator requires auth → 403 for non-admin, real 404 for admin (only `health` is exposed); an unlisted route/method combination (`PUT /api/v1/urls/{shortCode}`) is denied, not just unauthenticated |
| `ShortUrlRepositoryConcurrencyIntegrationTest` *(added this pass)* | 50 concurrent `recordClick` calls against the same row lose no increments — proves the atomic bulk-`UPDATE` claim under real concurrency rather than by assertion only |

## What was intentionally not duplicated

- No new test re-proves URL scheme/host validation at the controller layer — that's
  `UrlValidationServiceTest`'s job; controller tests only prove wiring (auth required,
  correct status codes), not validation logic already covered elsewhere.
- No new test re-proves the collision-retry *count* at the integration level — the DB
  `UNIQUE` constraint enforcing it is a Postgres-level guarantee already exercised
  indirectly by every integration test that creates a URL; `UrlServiceTest`'s mocked
  version is the right level to assert exact retry counts.

## Coverage (JaCoCo)

`./gradlew test` now runs `jacocoTestReport` automatically (`finalizedBy` on the `test`
task). Report: `build/reports/jacoco/test/html/index.html`. From the run in this session:

| Metric | Covered / Total |
|---|---|
| Instructions | 1679 / 1998 (~84%) |
| Lines | 353 / 397 (~89%) |
| Branches | 57 / 94 (~61%) |
| Methods | 108 / 135 (~80%) |
| Classes | 45 / 48 (~94%) |

No numeric threshold is enforced (`jacocoTestCoverageVerification` was deliberately not
added) — for a service this size, chasing a coverage percentage is a worse use of time than
targeting specific untested behavior, which is what this pass did. The uncovered branches
are concentrated in defensive/rarely-hit paths (some `GlobalExceptionHandler` framework
exception mappers, a few config classes with no branching logic to cover).

## Running the suite

```bash
./gradlew clean test         # requires Docker (Testcontainers)
./gradlew checkstyleMain     # static analysis, see "Quality-gate model" below
./gradlew build              # check (checkstyleMain + test) + assemble + jacocoTestReport
```

`./gradlew build` already runs `checkstyleMain` and `test` via its dependency on `check` — the
three commands above are shown separately because that's how CI runs them (as distinct,
individually-reportable steps), not because they're three independent things to remember to
run by hand.

## Quality-gate model

```text
Code / AI-assisted change
  ↓
Compile                        (./gradlew compileJava)
  ↓
Static/lint analysis           (./gradlew checkstyleMain — Checkstyle, project-specific ruleset)
  ↓
Unit tests                     (Tier 1 above)
  ↓
Integration tests              (Tier 3 above — Testcontainers, real Postgres/Redis)
  ↓
Security-focused tests/review  (Tier 2 above + SecurityLockdownIntegrationTest + manual review)
  ↓
Performance smoke validation   (scripts/performance-smoke-test.sh — see performance-validation.md)
  ↓
Engineer review/sign-off       (see ai-engineering-log.md "Engineer Approval and Human Sign-Off")
```

### Automated gates
Compile, Checkstyle (`checkstyleMain`), the full test suite (`test` — all three tiers above),
and coverage reporting (`jacocoTestReport`) all run automatically via `./gradlew build`, and
in CI on every push/PR to `main` (see [`.github/workflows/build.yml`](../.github/workflows/build.yml)).

### Human review gates
Security/risk review and engineer sign-off (see
[`ai-engineering-log.md`](ai-engineering-log.md#engineer-approval-and-human-sign-off) for the
specific change categories this applies to) are **not** automated — they are manual
engineering judgment calls made during this project's development, not something a CI badge
can certify. The performance smoke test
([`performance-validation.md`](performance-validation.md)) is also deliberately **not** a
mandatory CI gate: it's a local, manual engineering signal, not deterministic enough across
GitHub-hosted runner hardware to treat as a pass/fail check (see that document for why).

Nothing above is claimed as an automated gate unless it is actually wired into
`./gradlew build` or the CI workflow — the performance smoke test and the human-review steps
are explicitly listed as manual/local specifically because they are not automated.
