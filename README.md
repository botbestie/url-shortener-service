# URL Shortener Service

A production-style URL shortener built as an interview assessment project. It is a single Spring Boot application (not a microservice fleet) that demonstrates realistic engineering judgment: a real database with migrations, a cache that degrades gracefully, stateless JWT security, async analytics, and a test suite that includes real Postgres via Testcontainers rather than an in-memory substitute.

This project also demonstrates AI-assisted software engineering: the assessment objective, alongside a working shortener, is a documented record of what was AI-proposed, what was engineer-accepted/modified/rejected and why, and validation that actually happened (compiled, tested against real Postgres/Redis, smoke-tested) rather than assumed. See [Documentation](#documentation) below for the full record.

## Table of Contents

- [Overview](#overview)
- [Architecture](#architecture)
- [Documentation](#documentation)
- [Assumptions](#assumptions)
- [Technology Stack](#technology-stack)
- [Prerequisites](#prerequisites)
- [Running Locally](#running-locally)
- [Swagger / OpenAPI](#swagger--openapi)
- [API Examples](#api-examples)
- [Database Design](#database-design)
- [Security Decisions](#security-decisions)
- [Caching Strategy](#caching-strategy)
- [Reliability Decisions](#reliability-decisions)
- [Testing Strategy](#testing-strategy)
- [Quality Commands](#quality-commands)
- [Greenfield Implementation](#greenfield-implementation)
- [Brownfield Improvements](#brownfield-improvements)
- [Known Limitations](#known-limitations)
- [Future Improvements](#future-improvements)
- [Representative AI-Assisted Engineering Examples](#representative-ai-assisted-engineering-examples)
- [How AI Assistance Was Used](#how-ai-assistance-was-used)
- [Secure AI Usage & Human Sign-Off](#secure-ai-usage--human-sign-off)

## Overview

The service does five things:

1. **Create** a short URL for a destination, optionally with a custom alias and an expiry.
2. **Redirect** `GET /{shortCode}` publicly, with a 302, after checking the URL exists, is active, and hasn't expired.
3. **Return details** of a short URL to any authenticated user.
4. **Deactivate** a short URL (owner or admin only).
5. **Report click analytics** (total clicks, last accessed time) to the owner or admin only.

Everything else - Redis caching, async analytics, retrying short-code collisions, JWT security - exists in service of those five endpoints, not as independent showcases.

## Architecture

```
Client
  │
  ▼
Spring Security filter chain (stateless JWT resource server, deny-by-default)
  │
  ▼
Controllers (RedirectController, UrlController, AuthController)
  │
  ▼
UrlService  ──►  UrlCacheService ──► Redis (cache-aside, shortCode -> {url, active, expiresAt})
  │                                        │ miss / Redis down
  │                                        ▼
  └────────────────────────────────►  ShortUrlRepository ──► PostgreSQL (source of truth)
  │
  ▼
ApplicationEventPublisher ──► @Async ClickEventListener ──► atomic click_count/last_accessed_at UPDATE
```

PostgreSQL is the only source of truth. Redis is populated lazily on read and is allowed to fail without failing the request - see [Caching Strategy](#caching-strategy).

### Project structure

```
src/main/java/com/example/shortener/
├── ShortenerApplication.java
├── url/
│   ├── controller/   RedirectController, UrlController
│   ├── service/      UrlService, ShortCodeGenerator, ShortUrlWriter, UrlCacheService, CachedUrl
│   ├── repository/   ShortUrlRepository
│   ├── dto/           CreateUrlRequest, UrlResponse, UrlDetailsResponse, AnalyticsResponse
│   └── entity/        ShortUrl
├── analytics/         ClickRecordedEvent, ClickEventListener
├── security/           SecurityConfig, JwtAuthConverter, JwtDecoderConfig, JwtIssuer,
│                       AuthController (demo token issuer), Rest*Handler (401/403 JSON)
├── common/
│   ├── exception/     ErrorCode, ApiException hierarchy, GlobalExceptionHandler
│   ├── validation/    UrlValidationService
│   └── config/        AppProperties, RedisConfig, AsyncConfig
└── monitoring/         TraceIdFilter
```

Feature-oriented, not layer-oriented at the top level: everything about URLs lives under `url`, independent of whether it's a controller, service, or repository. `security`, `common`, `analytics`, and `monitoring` are cross-cutting and stay flat rather than nesting into `controller/service/repository` subpackages they don't need.

## Documentation

This README covers the essentials (setup, API, key decisions). The `docs/` directory has the detailed engineering record behind this assessment:

| Document | Contents |
|---|---|
| [`docs/architecture.md`](docs/architecture.md) | Component/request/redirect flow diagrams, DB/Redis/auth/analytics/error-handling detail, precise async/transaction semantics |
| [`docs/requirements-and-assumptions.md`](docs/requirements-and-assumptions.md) | Explicit spec requirements vs. engineering assumptions, with reasoning |
| [`docs/greenfield-scenario.md`](docs/greenfield-scenario.md) | The original shortener/redirect build, decomposed end to end |
| [`docs/brownfield-scenario.md`](docs/brownfield-scenario.md) | Adding Redis caching to the already-working redirect path |
| [`docs/ambiguous-scenario.md`](docs/ambiguous-scenario.md) | "Prevent abuse" treated as an intentionally ambiguous requirement |
| [`docs/ai-engineering-log.md`](docs/ai-engineering-log.md) | Task-by-task AI suggestion → engineer decision → validation, including bugs actually found by running the code |
| [`docs/ai-evidence/`](docs/ai-evidence/) | Narrative evidence records for this pass's directly-evidenced work (requirement analysis, collision-handling verification, rate-limiting fix, security review, test debugging) |
| [`docs/testing-strategy.md`](docs/testing-strategy.md) | Test tiers, what's covered, coverage numbers |
| [`docs/risks-and-tradeoffs.md`](docs/risks-and-tradeoffs.md) | Decision / benefit / risk / production-evolution table |
| [`docs/limitations.md`](docs/limitations.md) | What was intentionally left out and why |
| [`docs/performance-validation.md`](docs/performance-validation.md) | Local redirect-path smoke test methodology and actual results (not a production benchmark) |
| [`docs/final-engineering-summary.md`](docs/final-engineering-summary.md) | The full picture in one document |

## Assumptions

The spec deliberately left several things open. Rather than guessing silently, here's what was decided and why:

| Area | Assumption | Reasoning |
|---|---|---|
| **Authentication** | This service issues its own JWTs via `POST /api/v1/auth/token`, signed and verified with a shared HMAC secret. | No external IdP was specified and building one is out of scope. A self-issuing resource server keeps the assessment runnable end-to-end (curl/tests) without extra infrastructure. **This is explicitly not how production would work** - see [Security Decisions](#security-decisions). |
| **URL expiration** | Optional (`expiresAt` nullable). No expiry means the link never expires. | The spec's example request includes `expiresAt` but doesn't mandate it; forcing every link to expire seemed like an unjustified constraint. |
| **Custom aliases** | Optional, 3-20 chars of `[A-Za-z0-9_-]`. Colliding with an existing alias is a hard `409`, never silently retried. | A user-chosen alias is a deliberate choice; silently substituting a different code on collision would violate the user's intent. |
| **Authenticated creation** | `POST /api/v1/urls` requires auth; the creator becomes `owner_id` from the JWT `sub` claim. | Explicitly required by the spec; ownership is what makes delete/analytics authorization possible at all. |
| **301 vs 302** | 302 (temporary), as explicitly required. | A short link's destination can change (edit, deactivate), so caching the redirect permanently in browsers/CDNs (301) would be wrong even if the spec hadn't specified 302. |
| **Duplicate destination URLs** | Allowed. Creating the same destination twice yields two different short codes. | No uniqueness constraint was requested on `original_url`, and de-duplicating would mean two owners could "collide" on shared analytics for a URL neither fully controls. |
| **GET details vs GET analytics** | Details (`GET /api/v1/urls/{shortCode}`) is available to *any authenticated user* and deliberately excludes `clickCount`/`lastAccessedAt`; analytics is owner/admin-only. | The spec states these two access levels side by side. Including click stats in the wide-access details endpoint would leak owner-only data through a different door. |
| **Deactivated vs missing** | A deactivated (`active=false`) short code returns the same `404 URL_NOT_FOUND` as one that never existed, on both redirect and details lookup paths that don't already know the row. | Avoids leaking "this code used to exist" to unauthenticated callers. |
| **Rate limiting** | Fixed-window counter (60 req/min authenticated, 30 req/min anonymous by default), Redis-backed so limits hold across instances. Keyed by JWT subject for authenticated calls, client IP otherwise; `/actuator/**` is exempt. Fails open (request allowed) if Redis is unreachable, consistent with the cache's "Redis is never the source of truth" contract. | No rate-limiting requirement was specified beyond the error code list, but abuse protection on a public redirect endpoint is a reasonable default. Implemented with a plain Lua INCR+EXPIRE script via the existing Redis connection rather than Bucket4j, to avoid a second, non-lazily-connecting Redis client that would undermine the existing Redis-down resilience story (see `RedisFallbackIntegrationTest`). |

## Technology Stack

Java 21 · Spring Boot 3.3 (Web, Data JPA, Security, OAuth2 Resource Server, Data Redis, Validation, Actuator) · Gradle · PostgreSQL 16 · Flyway · Redis 7 · jjwt (demo token issuance) · springdoc-openapi 2.6.0 (Swagger UI) · Lombok · JUnit 5 · Mockito · AssertJ · Testcontainers · Docker Compose.

## Prerequisites

- Java 21 available locally (the project's Gradle toolchain compiles against 21 regardless of which JDK launches Gradle itself - see the note below)
- Docker + Docker Compose (for local Postgres/Redis, and for the Testcontainers-based test suite)
- No manual PostgreSQL/Redis install needed - `docker-compose.yml` provides both

**Gradle/JDK note:** this project targets Java 21. Run the Gradle wrapper using JDK 21 to ensure consistent local and CI behavior:
```bash
export JAVA_HOME=/path/to/your/jdk-21
./gradlew clean test
```
Validated in this session with Gradle 8.10.2 running under JDK 21.0.8 - 62/62 tests passing.

## Running Locally

```bash
# 1. Start Postgres + Redis
docker compose up -d

# 2. Run the app (uses the docker-compose defaults out of the box)
./gradlew bootRun
```

The app comes up on `http://localhost:8080`. Health check at `http://localhost:8080/actuator/health`.

Config is entirely environment-variable driven (see `application.yml`) with local-dev fallbacks that match `docker-compose.yml`'s defaults - nothing sensitive is hardcoded. Copy `.env.example` to `.env` to override the Compose stack's credentials/ports locally.

To run the test suite (unit + Testcontainers integration tests; requires Docker):

```bash
./gradlew test
```

## Swagger / OpenAPI

Swagger/OpenAPI is generated automatically from the existing controllers without controller-level OpenAPI annotations. DTO-level `@Schema` examples are used only to improve Swagger request examples (`CreateUrlRequest`, `TokenRequest` - see the javadoc on those classes for why a type-level example is used instead of per-field examples):

- **Swagger UI:** http://localhost:8080/swagger-ui/index.html (or the redirect at http://localhost:8080/swagger-ui.html)
- **OpenAPI JSON:** http://localhost:8080/v3/api-docs

Both paths are intentionally public (`SecurityConfig` permits them explicitly) since they only serve documentation, not application data - every other route keeps the existing deny-by-default model.

**Calling protected endpoints from Swagger UI:**

1. Get a demo JWT first, outside Swagger UI (see [API Examples](#api-examples) below) - there's no login form to generate one from inside Swagger itself, since `POST /api/v1/auth/token` just returns a bearer token, not a browser session:
   ```bash
   curl -X POST http://localhost:8080/api/v1/auth/token \
     -H "Content-Type: application/json" \
     -d '{"subject": "alice", "admin": false}'
   ```
2. In Swagger UI, click **Authorize** (top right).
3. Paste the token value into the field - just the raw JWT, Swagger UI adds the `Bearer ` prefix itself - and click **Authorize**, then **Close**.
4. Every subsequent "Try it out" request (e.g. `POST /api/v1/urls`) now sends that token automatically. The padlock icon appears only on operations that actually require it - `OpenApiConfig`'s `OperationCustomizer` bean clears the security requirement specifically for `POST /api/v1/auth/token` and `GET /{shortCode}`, so Swagger's display matches `SecurityConfig`'s actual allowlist rather than showing every operation as protected.

## API Examples

All examples assume `docker compose up -d && ./gradlew bootRun`.

**Get a demo token** (see [Security Decisions](#security-decisions) for why this endpoint exists):

```bash
curl -X POST http://localhost:8080/api/v1/auth/token \
  -H "Content-Type: application/json" \
  -d '{"subject": "alice", "admin": false}'
# {"accessToken":"eyJ...","tokenType":"Bearer"}
```

**Create a short URL:**

```bash
curl -X POST http://localhost:8080/api/v1/urls \
  -H "Content-Type: application/json" \
  -H "Authorization: Bearer $TOKEN" \
  -d '{
        "url": "https://www.example.com/products/123",
        "customAlias": null,
        "expiresAt": "2028-12-31T23:59:59Z"
      }'
```

```json
{
  "shortCode": "Sj7QJ9U",
  "shortUrl": "http://localhost:8080/Sj7QJ9U",
  "originalUrl": "https://www.example.com/products/123",
  "createdAt": "2026-08-19T14:59:37.788277Z",
  "expiresAt": "2028-12-31T23:59:59Z"
}
```

**Redirect (public):**

```bash
curl -i http://localhost:8080/Sj7QJ9U
# HTTP/1.1 302
# Location: https://www.example.com/products/123
```

**Get details (authenticated):**

```bash
curl http://localhost:8080/api/v1/urls/Sj7QJ9U -H "Authorization: Bearer $TOKEN"
```

**Analytics (owner/admin only):**

```bash
curl http://localhost:8080/api/v1/urls/Sj7QJ9U/analytics -H "Authorization: Bearer $TOKEN"
# {"shortCode":"Sj7QJ9U","totalClicks":1,"lastAccessedAt":"2026-08-19T14:59:38.042941Z"}
```

**Deactivate (owner/admin only):**

```bash
curl -X DELETE http://localhost:8080/api/v1/urls/Sj7QJ9U -H "Authorization: Bearer $TOKEN"
# 204 No Content
```

**Error shape** (consistent across every non-2xx response):

```json
{
  "code": "INVALID_URL",
  "message": "URL scheme must be http or https",
  "timestamp": "2026-08-19T14:59:39.327853Z",
  "traceId": "0bec755c-4018-4e29-8c8b-71c67c86b42c",
  "path": "/api/v1/urls"
}
```

## Database Design

Single table, `short_url` (Flyway `V1__create_short_url_table.sql`):

| Column | Type | Notes |
|---|---|---|
| `id` | UUID PK | Generated client-side via Hibernate's `@UuidGenerator` |
| `short_code` | VARCHAR(20) | **UNIQUE** - see below |
| `original_url` | VARCHAR(2048) | Validated destination |
| `owner_id` | VARCHAR(255) | JWT `sub` of the creator; indexed |
| `active` | BOOLEAN | Soft-delete flag |
| `click_count` | BIGINT | Updated only via atomic `UPDATE ... SET click_count = click_count + 1` |
| `last_accessed_at` | TIMESTAMPTZ | Nullable |
| `expires_at` | TIMESTAMPTZ | Nullable; partial index `WHERE expires_at IS NOT NULL` |
| `created_at` / `updated_at` | TIMESTAMPTZ | Hibernate `@CreationTimestamp`/`@UpdateTimestamp` |
| `version` | BIGINT | JPA optimistic locking |

### Why the unique constraint + retry, not just `existsByShortCode`

The generator (`ShortCodeGenerator`) produces a random Base62 code via `SecureRandom`. A naive implementation would do:

```
if (!repository.existsByShortCode(code)) { repository.save(...); }
```

This has a **TOCTOU (time-of-check-to-time-of-use) race**: two concurrent requests (different threads, or different app instances behind a load balancer) can both check the same not-yet-used code, both see "available" in the gap before either writes, and both proceed to insert. The check alone cannot prevent this - no lock is held between the read and the write.

The only construct that's atomic across concurrent transactions is a **database-level `UNIQUE` constraint** (`uq_short_url_short_code`). The app therefore treats a constraint violation as an expected, retryable outcome:

- **Auto-generated codes**: `UrlService` retries up to `app.shortcode.max-generation-attempts` (default 5) times with a fresh random code on each `DataIntegrityViolationException`.
- **Custom aliases**: a collision fails immediately as `409 ALIAS_ALREADY_EXISTS` - retrying with a different code than what the user explicitly requested would be wrong.

There's a second, less obvious concurrency issue this design has to work around: **each insert attempt runs in its own `REQUIRES_NEW` transaction** (`ShortUrlWriter.insertAttempt`), not one shared transaction across the retry loop. After a constraint violation, Spring/JPA typically marks the *current* transaction rollback-only - continuing to use the same persistence context for a retry inside that same transaction would fail with `UnexpectedRollbackException` at commit. `REQUIRES_NEW` gives each attempt an independent transaction, so a failed attempt doesn't poison the next one. This also has to be a separate Spring bean from `UrlService`: calling an `@Transactional` method via `this.insertAttempt(...)` from within the same class bypasses Spring's proxy, so the transaction boundary silently wouldn't apply - a classic Spring AOP self-invocation pitfall.

## Security Decisions

- **Stateless JWT resource server.** No sessions, no cookies, `csrf` disabled (nothing session-based to forge).
- **Self-issued tokens, explicitly flagged.** `AuthController`/`JwtIssuer` mint tokens for any subject/role - there is no user database or external IdP in this assessment. This is called out loudly in code comments (`AuthController` has a large doc comment) and here: **do not treat this endpoint as a real login system.**

  > The token endpoint exists only to make the assessment runnable without an external identity provider.
  >
  > In production, token issuance would be removed from this service and delegated to an external IdP such as Okta, Ping Identity, Cognito, Auth0, or Microsoft Entra ID.

  A production deployment would delete `AuthController`/`JwtIssuer` entirely and point `JwtDecoderConfig` at that IdP's JWKS endpoint (`issuer-uri`), validating access tokens only - never issuing them.
- **Weak/default secret detection.** `JwtDecoderConfig` fails fast at startup if `app.jwt.secret` is shorter than the HS256 minimum (32 bytes), and logs a loud warning if it's still the shipped local-dev placeholder - visibility without breaking the "runnable out of the box" local/demo flow. See [`docs/risks-and-tradeoffs.md`](docs/risks-and-tradeoffs.md).
- **Issuer validated on decode.** `NimbusJwtDecoder.withSecretKey(...)` only validates timestamps by default (unlike the `issuer-uri` autoconfiguration path); `JwtDecoderConfig` explicitly adds a `JwtIssuerValidator` so a token's `iss` claim must match `app.jwt.issuer`.
- **Spring Boot has no autoconfiguration for HMAC-secret JWT decoding.** Only `jwk-set-uri`, `issuer-uri`, and `public-key-location` are supported out of the box; a symmetric secret needs a hand-built `JwtDecoder` (`JwtDecoderConfig`, using `NimbusJwtDecoder.withSecretKey(...)`). This was discovered by actually running the integration tests, not by inspection - see [How AI Assistance Was Used](#how-ai-assistance-was-used).
- **Deny-by-default routing.** `SecurityConfig` allowlists exactly: public health check, the demo token endpoint, the authenticated URL endpoints, and the public single-segment redirect - then `anyRequest().denyAll()`. Nothing reachable is implicitly permitted.
- **Actuator locked down.** Only `/actuator/health` is public; everything else under `/actuator/**` requires `ROLE_ADMIN` (and only `health` is even exposed via `management.endpoints.web.exposure.include`, so most of it 404s regardless).
- **Ownership checks live in the service layer, not `@PreAuthorize`.** Knowing whether the caller owns a resource requires loading it first, so there's no security-annotation shortcut; `UrlService.requireOwnerOrAdmin` is a plain method, which also makes it trivially unit-testable with Mockito and no Spring Security on the test classpath.
- **Consistent, safe error responses.** `RestAuthenticationEntryPoint`/`RestAccessDeniedHandler` produce the same `{code, message, timestamp, traceId, path}` shape as `GlobalExceptionHandler`, for failures that happen before `DispatcherServlet` (missing/invalid JWT, denied route) as well as after. No stack traces or exception class names ever reach the client.
- **No JWT logging.** The token is never written to logs; `org.springframework.security` is capped at `WARN` in `application.yml` specifically to avoid framework debug-level logging of request/token internals.
- **URL validation as its own component** (`UrlValidationService`): allowlists `http`/`https`, requires a hostname, rejects userinfo-in-URL (`https://trusted.com@evil.com`, a phishing/URL-confusion vector), and caps length. Parses with `java.net.URI`, not `java.net.URL` - `URI` is purely syntactic, while constructing a `URL` can trigger a protocol handler lookup, which is unnecessary risk for validating untrusted input.
- **Reserved-alias denylist.** `GET /{shortCode}` is a public, single-path-segment wildcard. A user-chosen custom alias could in principle be crafted to shadow a real single-segment route (none exist today, but "not today" isn't a permanent guarantee). `UrlService` denylists a small set of reserved words (`api`, `actuator`, `swagger-ui`, `v3`, `favicon.ico`, `auth`, `error`) as custom aliases - a cheap, permanent close of that gap.
- **CORS allowlist**, not `*`: `app.cors.allowed-origins` (default `http://localhost:3000`), `allowCredentials=false` since bearer tokens don't need credentialed CORS.

### SSRF: not applicable today, but worth stating precisely

This service never makes outbound HTTP requests to a destination URL - it stores the URL and returns it as a `Location` header; the *client's browser* follows the redirect, not the server. That means classic SSRF (server tricked into hitting `http://169.254.169.254/latest/meta-data`, an internal admin panel, etc.) **does not apply to the current feature set**, and `UrlValidationService` deliberately does not block private/loopback hosts - doing so would be solving a problem this service doesn't have, at the cost of legitimately rejecting internal test URLs.

This changes the moment a *server-side* feature is added that fetches the destination - e.g., a link-preview thumbnail, a "check this link is still alive" health check, or metadata scraping (title/OG tags) for the details endpoint. At that point:

- The fetch must be made from a component with no access to internal networks/cloud metadata endpoints (network policy, not just application code).
- Resolve the hostname and validate the resulting IP is not link-local/private/loopback **at fetch time**, not just at creation time (DNS can be rebound between validation and fetch - "DNS rebinding").
- Disable redirect-following in the HTTP client used for the fetch, or re-validate the target on every hop.
- Apply strict timeouts and response size caps.

None of this exists in the codebase today because no such feature exists; it's documented here so it isn't silently forgotten if one is added later.

## Caching Strategy

Cache-aside, explicit (not `@Cacheable` annotations): `UrlCacheService` wraps a `RedisTemplate<String, Object>` with plain `get`/`put`/`evict` methods, each wrapping Redis calls in try/catch and logging-then-falling-back on any failure - connection refused, timeout, or serialization error. **Redis is never the source of truth**; every method degrades to "go read Postgres" rather than propagating the failure.

```
GET /{shortCode}
   │
   ▼
Redis GET
   ├─ hit  → validate active/expiry from cached data → serve
   └─ miss/error → Postgres SELECT → validate → Redis SET (best-effort) → serve
```

**What's actually cached is not the raw URL string** - it's a small `CachedUrl(originalUrl, active, expiresAt)` projection. The spec frames this as "shortCode -> originalUrl", but caching only the string would mean every redirect, cache hit or not, still needs a Postgres round trip just to check `active`/`expires_at` - which defeats the purpose of caching the hot redirect path at all. Caching the three fields needed to make the full redirect decision lets a cache hit skip the database entirely.

Values are serialized as JSON (`GenericJackson2JsonRedisSerializer` with a `JavaTimeModule`-registered `ObjectMapper`), not Java's default serialization - readable in `redis-cli`, and not coupled to JVM serialization compatibility across deploys.

Verified with a dedicated integration test (`RedisFallbackIntegrationTest`) that points Redis at a port nothing listens on and confirms create+redirect still work end-to-end through Postgres alone.

## Reliability Decisions

- **Database uniqueness**: covered above (unique constraint + `REQUIRES_NEW` retry).
- **Redis fallback**: covered above.
- **Optimistic locking** (`@Version`): protects the deactivate path from lost updates under concurrent modification; `ObjectOptimisticLockingFailureException` is mapped to `409 CONCURRENT_MODIFICATION` rather than a generic 500.
- **Click counting bypasses optimistic locking on purpose**: `recordClick` is a single atomic `UPDATE ... SET click_count = click_count + 1 ...` JPQL bulk update, not a load-mutate-save through the versioned entity. Bulk updates don't check `@Version` at all, which is intentional here - the increment is atomic at the database level regardless, and going through the entity would mean concurrent redirects for the same code losing updates to `@Version` conflicts.
- **Async analytics is decoupled from the redirect below executor saturation, not unconditionally**: `ClickRecordedEvent` is published via `ApplicationEventPublisher` and consumed by an `@Async`-annotated listener on a dedicated bounded thread pool (`AsyncConfig`, core 2 / max 4 / queue 500). Under normal load, analytics genuinely never touches the redirect thread. If the queue saturates, `CallerRunsPolicy` runs the task on the caller thread instead of dropping the click or rejecting the request - a deliberate "degrade gracefully, don't lose data silently" choice, but it means redirect latency can, under sustained saturation, depend on an analytics write after all. In-process events are also not durable: a process crash between the redirect returning and the async update completing loses that click with no replay. See [`docs/architecture.md`](docs/architecture.md#analytics--precise-async-and-transaction-semantics) for the full semantics. **At real scale, this in-process listener is exactly the seam where a Kafka topic or SQS queue would replace it** - the event shape (`ClickRecordedEvent`) doesn't need to change, only what consumes it.
- **Async exceptions don't vanish silently**: `@Async void` methods swallow exceptions by default; `AsyncConfig` registers a custom `AsyncUncaughtExceptionHandler` that logs them.
- **Graceful shutdown**: `server.shutdown: graceful` + `spring.lifecycle.timeout-per-shutdown-phase: 20s`; verified manually that a `SIGTERM` produces an orderly Hikari pool / JPA `EntityManagerFactory` shutdown rather than dropped connections.
- **Health checks**: `/actuator/health` (public) reports Postgres and Redis health via Boot's auto-configured indicators; `management.endpoint.health.probes.enabled: true` exposes liveness/readiness groups for container orchestration.
- **Structured logging, no sensitive data**: every request gets a `traceId` (from an inbound `X-Trace-Id` header if present, else generated) via `TraceIdFilter`, propagated through MDC into both application logs and every error response - so a client-visible failure can be correlated with server logs without ever exposing internals to the client. JWTs are never logged (see Security Decisions).

## Testing Strategy

66 tests, three tiers (see [`docs/testing-strategy.md`](docs/testing-strategy.md) for the full per-class breakdown and current coverage numbers):

**Unit (Mockito, no Spring context)**
- `ShortCodeGeneratorTest` - length, charset, distinctness across 1000 samples.
- `UrlValidationServiceTest` - valid http/https accepted; `javascript:`, `file:`, `ftp:`, `data:`, `mailto:` rejected; missing host rejected; userinfo rejected; oversized/blank/malformed rejected.
- `UrlServiceTest` - creation happy path, invalid-URL propagation, duplicate custom alias (no retry), generated-code collision retry (verifies retry count), retry exhaustion, cache hit/miss/fallback paths, expired/inactive redirect handling, owner/non-owner/admin authorization for deactivate and analytics.

**Controller/security (`@WebMvcTest` + `spring-security-test`)**
- `UrlControllerSecurityTest` - `POST` without JWT → 401; authenticated `POST` → 201; non-owner `DELETE` → 403 (service-mocked to throw `ForbiddenException`, proving the controller/security layer maps it correctly).
- `RedirectControllerSecurityTest` - public redirect works with no `Authorization` header, through the *real* `SecurityConfig` filter chain.

These use `SecurityMockMvcRequestPostProcessors.jwt()` to stand in for a decoded token (bypassing `JwtDecoder`, which is `@MockBean`-stubbed purely to satisfy the resource-server configurer's bean wiring) - the point is to test the app's own authorization rules, not re-test Nimbus's JWT parsing.

**Integration (Testcontainers, real Postgres - not H2)**
- `UrlLifecycleIntegrationTest` - full create → redirect (cache miss then cache hit) → analytics → delete → post-delete redirect (404) lifecycle, driven through `MockMvc` with a **genuinely signed JWT** from the real `JwtIssuer` bean and a real Redis container, exercising the entire stack including the actual security filter chain and `JwtDecoder`.
- `RedisFallbackIntegrationTest` - same create+redirect flow with Redis pointed at an unreachable port, proving the fallback claim in [Caching Strategy](#caching-strategy) rather than just asserting it in prose.

Run everything: `./gradlew test` (requires Docker for Testcontainers). All 66 tests pass; the app was also manually smoke-tested end-to-end against `docker compose up -d` + `./gradlew bootRun` (auth, create, redirect, details, analytics, cross-user delete rejection, delete, post-delete 404, invalid-scheme rejection, actuator lockdown, graceful shutdown on `SIGTERM`).

## Quality Commands

```bash
./gradlew clean test        # unit + controller-security + Testcontainers integration tests
./gradlew checkstyleMain    # static analysis (project-specific ruleset, main sources only)
./gradlew build             # check (checkstyleMain + test) + assemble + JaCoCo coverage report
```

`./gradlew build` runs `jacocoTestReport` (wired via `finalizedBy` on the `test` task) and produces an HTML/XML coverage report at `build/reports/jacoco/test/html/index.html`. No numeric coverage threshold is enforced — see [`docs/testing-strategy.md`](docs/testing-strategy.md) for the current numbers and the reasoning for not gating on an arbitrary target. Checkstyle was added with a small, project-specific ruleset ([`config/checkstyle/checkstyle.xml`](config/checkstyle/checkstyle.xml) — unused/wildcard/redundant imports, empty catch blocks, tabs, trailing newline) rather than an off-the-shelf strict style guide, specifically to avoid hundreds of cosmetic violations against this codebase's existing style; it currently passes with 0 violations. SpotBugs/OWASP Dependency-Check were evaluated and not added, for the same "avoid destabilizing the build for marginal benefit at this project's size" reasoning; see [`docs/risks-and-tradeoffs.md`](docs/risks-and-tradeoffs.md).

A local performance smoke test for the redirect path is also available (not part of the automated gate — see below): `./scripts/performance-smoke-test.sh`. Full methodology and actual captured results: [`docs/performance-validation.md`](docs/performance-validation.md).

**Automated quality gate:** [`.github/workflows/build.yml`](.github/workflows/build.yml) runs Checkstyle, the full test suite, and the build on every push/PR to `main`, on a GitHub-hosted runner with Docker preinstalled (Testcontainers works with no extra service configuration). The workflow fails the run if any step fails. The performance smoke test is deliberately **not** part of this automated gate — see [`docs/testing-strategy.md`](docs/testing-strategy.md#quality-gate-model) for why (not deterministic enough across shared CI runner hardware to treat as pass/fail), and [`docs/ai-engineering-log.md`](docs/ai-engineering-log.md#engineer-approval-and-human-sign-off) for which gates are automated versus manual engineer review.

## Greenfield Implementation

This was built as a single greenfield pass rather than a literal "v1 then upgrade" sequence, because starting from a deliberately weaker version and then improving it in the same session would mean shipping known-worse code temporarily for no reader benefit. The [Brownfield Improvements](#brownfield-improvements) section below instead documents, retrospectively, what a naive first pass would have looked like for the three areas the assessment calls out, and why the shipped version is different.

## Brownfield Improvements

**1. Redirect lookups: naive would be "always hit Postgres."**
*Before:* `GET /{shortCode}` → `repository.findByShortCode(shortCode)` → check active/expiry → redirect. Correct, but every redirect - the highest-traffic endpoint by construction - pays a full database round trip.
*After:* `UrlCacheService` cache-aside in front of it, caching a `{originalUrl, active, expiresAt}` projection so a cache hit never touches Postgres, with explicit try/catch fallback so a Redis outage degrades to the "before" behavior instead of taking the endpoint down.
*Why not just `@Cacheable`:* the annotation-driven approach doesn't give you a clean place to implement "on any Redis failure, silently continue without cache" - you'd need a custom `CacheErrorHandler` anyway, and you'd still need custom logic for the active/expiry check against cached data. Explicit code ended up simpler than fighting the abstraction, and it's directly unit-testable with Mockito.

**2. Analytics: naive would be synchronous.**
*Before:* inside the request handling the redirect, `click_count++` and `save()` before returning the 302. Simple, but couples redirect latency to a database write, and a slow/contended analytics write directly slows down every redirect.
*After:* `ApplicationEventPublisher.publishEvent(new ClickRecordedEvent(...))` right before returning, consumed by an `@Async` listener on a dedicated executor that performs a single atomic `UPDATE` statement. The redirect response no longer waits on it at all.
*Scaling further:* the event shape and "publish, don't call directly" boundary is exactly what would carry over to a Kafka topic or SQS queue if click volume outgrew a single JVM's in-process executor - noted in code comments on `ClickRecordedEvent` and [Reliability Decisions](#reliability-decisions).

**3. Short code collisions: naive would be `existsByShortCode` then `save`.**
*Before:* check-then-insert, which has the TOCTOU race explained in [Database Design](#database-design) - correct in a single-instance, low-concurrency demo, silently wrong the moment there are two app instances or enough throughput to hit the gap.
*After:* DB-level `UNIQUE` constraint as the actual uniqueness guarantee, with `ShortUrlWriter.insertAttempt` isolated in its own `REQUIRES_NEW` transaction so a collision on one attempt doesn't poison the retry, called in a bounded retry loop from `UrlService`.

## Known Limitations

- **No real identity provider.** `AuthController` is a demo-only token issuer; anyone can mint a token for any subject. Explicitly flagged in code and docs, not hidden.
- **No pagination/listing endpoint.** There is no "list my URLs" endpoint - only lookup by known short code. `owner_id` is indexed in anticipation of this, but the endpoint itself is out of scope for the stated requirements.
- **Click analytics is a single counter + last-accessed timestamp**, not a detailed event log (no referrer, browser, geo, etc.). Sufficient for the stated `totalClicks`/`lastAccessedAt` requirement; a real analytics product would need an append-only event table.
- **No expired-link cleanup job.** Expired links simply stop redirecting (`410`/`404` semantics enforced at read time); rows are never purged. The partial index on `expires_at` anticipates a future cleanup job but none is scheduled.
- **Single-instance Redis and Postgres** in `docker-compose.yml` - no HA/replication, appropriate for local development, not for production topology.

## Future Improvements

- Swap the in-process `@Async` analytics listener for Kafka/SQS if click volume grows past what a single JVM's executor should absorb.
- A `GET /api/v1/urls` listing endpoint (owner-scoped, paginated) - `owner_id` is already indexed for this.
- Scheduled cleanup of long-expired, inactive rows.
- Real IdP integration (replace `AuthController`/`JwtIssuer`/`JwtDecoderConfig`'s secret-key setup with a JWKS-based `issuer-uri` pointing at Auth0/Cognito/Keycloak).
- Detailed click-event log (referrer, user agent, coarse geo) as a separate append-only table, if product requirements ever need it - deliberately not built now to avoid over-engineering the assessment scope.

## Representative AI-Assisted Engineering Examples

A scannable sample of the pattern used throughout this project - full details, including which entries are directly evidenced from this pass versus retrospectively reconstructed from code/docs, are in [`docs/ai-engineering-log.md`](docs/ai-engineering-log.md).

**1. Short-code collision handling**
Initial/reconstructed approach: `existsByShortCode()` then insert → engineer finding: TOCTOU race (two concurrent requests can both see "available" before either writes) → final approach: DB `UNIQUE` constraint + bounded retry + isolated (`REQUIRES_NEW`) transaction per attempt → validated by `UrlServiceTest`'s collision-retry and retry-exhaustion tests.

**2. Redis Lua serializer bug**
Issue: the app's JSON-configured `RedisTemplate` quoted the Lua script's numeric expiry argument (`"60"` instead of `60`), silently breaking `EXPIRE` on every fresh rate-limit key → found by a real-Redis integration test asserting the key's actual TTL, not a mock → fix: give `RateLimitService` its own `StringRedisTemplate` → validated by `RateLimitServiceRedisIntegrationTest`.

**3. JWT HS256 signing mismatch**
Issue: `Keys.hmacShaKeyFor(secretBytes)` infers HS384 for the configured secret's byte length instead of the HS256 the decoder expected, so every token failed verification → found by an integration test getting `401` instead of `201` on a real signed token → fix: explicit `SecretKeySpec` + `Jwts.SIG.HS256` on both signing and verification sides.

**4. Anonymous rate-limit bypass**
Issue: `RateLimitFilter` trusted a client-supplied `X-Forwarded-For` header unconditionally → risk: with no reverse proxy in front of this service, any caller could spoof a new claimed IP per request and bypass the 30/min anonymous limit entirely → found and fixed in this pass: key off `request.getRemoteAddr()` (the real socket peer address) instead; production behind a trusted proxy is documented, not implemented (see [`docs/architecture.md`](docs/architecture.md#request-flow-authenticated-api)) → validated by `RateLimitFilterTest.anonymousRequestIgnoresClientSuppliedXForwardedForHeader`.

**5. Unmapped request returned 500 instead of 404**
Issue: `NoResourceFoundException` (Spring's fallback for any request that clears security but matches no controller/actuator mapping) fell through `GlobalExceptionHandler`'s catch-all and was reported as a generic `500` → found by `SecurityLockdownIntegrationTest` hitting an unexposed actuator endpoint as an admin → fix: a dedicated handler mapping it to `404 NOT_FOUND`.

Each followed the same shape: **implementation assumption → engineer review → issue identified → fix → validation** - never a fix claimed without a passing test to back it.

## How AI Assistance Was Used

This project was built with Claude (Anthropic) as a pair-programming collaborator inside Claude Code, working directly in this repository with a real compiler, a real test runner, and real Docker containers - not just generating code from a prompt and stopping. Every claim below is about what actually happened in this session, distinguishing what the AI proposed from what was accepted, modified, or rejected and why.

**Requirement interpretation.** The original spec left several things ambiguous (URL expiration optionality, custom alias collision behavior, what "GET details" vs "GET analytics" should each expose). *AI suggestion:* surface each ambiguity as an explicit, documented assumption rather than silently picking one. *Engineering decision:* accepted as-is - this is exactly the "do not silently make assumptions" instruction the assessment itself asked for, and the assumptions table above is the direct result.

**Code generation.** All production code (entity, repository, services, controllers, security config, exception handling) was generated by Claude, incrementally, package by package, compiling after each stage rather than writing everything and debugging at the end. *Engineering decision:* accepted the vast majority as generated; the two deviations worth noting are below.

**Edge-case identification via actually running things, not just reasoning about them.** Two concrete bugs were caught this way, not by inspection:
1. *`Keys.hmacShaKeyFor()` algorithm mismatch.* The generated code originally used jjwt's `Keys.hmacShaKeyFor(secretBytes)` to build the signing key, which silently infers HS384 for a 55-byte secret instead of the HS256 the manually-configured `JwtDecoder` expected. This produced a 100% token-verification failure - but only surfaced when the Testcontainers integration test actually POSTed with a real signed token and got `401` instead of `201`. *Engineering decision:* fixed by using an explicit `SecretKeySpec` + `Jwts.SIG.HS256` on both the signing and verifying sides, and documented the pitfall in code comments and this README, since it's a genuinely non-obvious trap (the code compiles fine and looks correct; it just silently signs with the wrong algorithm).
2. *No Spring Boot autoconfiguration for HMAC `JwtDecoder`.* The initial design assumed `spring.security.oauth2.resourceserver.jwt.secret-key` was a real, autoconfigured Spring Boot property (it was, in older reasoning/training data patterns, conflated with community examples). Running the same integration test surfaced a `NoSuchBeanDefinitionException` for `JwtDecoder` at context startup. *Engineering decision:* verified against the actual `spring-boot-autoconfigure-3.3.4.jar` bytecode (decompiled the relevant condition classes) rather than continuing to guess, confirmed only `jwk-set-uri`/`issuer-uri`/`public-key-location` are autoconfigured, and added an explicit `JwtDecoderConfig` bean.

Both of these are exactly the class of bug that "looks right" in a code review but fails at runtime - which is why this project was actually compiled, actually tested against real Postgres/Redis containers, and actually smoke-tested with live `curl` requests against a running instance, rather than treated as done once the code was generated.

**Test generation.** The original build's 38 tests (unit, `@WebMvcTest` security tests, Testcontainers integration tests) were generated by Claude; a later engineering-assessment pass added 24 more targeting gaps found by inspection (62 total as of the current suite - see [`docs/testing-strategy.md`](docs/testing-strategy.md) and [`docs/ai-engineering-log.md`](docs/ai-engineering-log.md)). *Engineering decision:* the split between Mockito-only unit tests for pure logic (authorization, retry behavior, validation) versus real-Postgres integration tests for anything touching persistence/security end-to-end was a deliberate choice to keep the fast tests fast and reserve containers for what actually needs them - matching the assessment's explicit "don't rely only on H2" instruction by not using H2 anywhere.

**Security review.** *AI suggestion:* several hardening choices beyond the letter of the spec - rejecting userinfo-in-URL (phishing vector), a reserved-alias denylist to prevent a custom alias from theoretically shadowing a real route, treating deactivated URLs as `404` instead of a distinguishable status (avoids leaking "this used to exist"), capping actuator exposure to `health` only. *Engineering decision:* accepted all of these - each is cheap, doesn't change the public contract, and closes a real (if narrow) gap.

**Refactoring.** Mid-build, the initial `spring.cache.type: redis` + `@Cacheable`-based caching plan was abandoned in favor of an explicit `UrlCacheService` once it became clear the "gracefully fall back to Postgres if Redis is down" requirement needed custom failure handling that fights the declarative annotation model. *Engineering decision:* this was a judgment call made and explained in real time (see [Caching Strategy](#caching-strategy)), not left as leftover dead configuration - the unused `spring.cache.*` block was removed from `application.yml` rather than left stale.

**Documentation.** This README was generated by Claude summarizing decisions actually made during the build (verified against the real final code, not aspirational descriptions of a plan) rather than written before the code existed.

## Secure AI Usage & Human Sign-Off

AI assistance in this project was restricted to source code, synthetic/local test data, architecture reasoning, documentation, and development artifacts appropriate for the assessment. Production credentials, customer data, and proprietary production datasets were not intentionally supplied to the AI assistant, and application secrets stay externalized via environment variables rather than embedded in prompts or committed source (see [Security Decisions](#security-decisions)).

AI-generated changes were treated as candidate output, not trusted output - every change went through `Requirement → Engineer analysis → Task definition → AI assistance → Candidate change → Automated validation → Security/risk review → Engineer sign-off → Accepted change`, with high-impact categories (auth, JWT config, schema changes, API contracts, transaction/concurrency behavior, cache consistency, rate limiting, delete semantics, CI/infra, sensitive logging, dependency changes) specifically called out as requiring engineer review beyond a passing test suite. Full policy and rationale: [`docs/ai-engineering-log.md`](docs/ai-engineering-log.md#secure-ai-usage).
