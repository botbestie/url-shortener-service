# Architecture

This document describes the system as implemented, not as planned. Every claim here was
checked against the actual source in `src/main/java/com/example/shortener` while writing
this file. See [`requirements-and-assumptions.md`](requirements-and-assumptions.md) for
which decisions were spec-mandated versus engineering judgment calls.

## System components

```mermaid
flowchart TB
    Client([Client])
    TraceId[TraceIdFilter]
    RateLimit[RateLimitFilter]
    SecChain[Spring Security filter chain\nstateless JWT resource server]
    Redirect[RedirectController]
    UrlApi[UrlController]
    Auth[AuthController - demo only]
    UrlService[UrlService]
    Cache[UrlCacheService]
    Redis[(Redis)]
    Repo[ShortUrlRepository]
    Postgres[(PostgreSQL)]
    Events[ApplicationEventPublisher]
    Listener[ClickEventListener - @Async]
    Executor[analyticsExecutor\ncore 2 / max 4 / queue 500]

    Client --> TraceId --> RateLimit --> SecChain
    SecChain --> Redirect
    SecChain --> UrlApi
    SecChain --> Auth
    Redirect --> UrlService
    UrlApi --> UrlService
    UrlService --> Cache --> Redis
    UrlService --> Repo --> Postgres
    UrlService --> Events --> Executor --> Listener --> Repo
```

- **Feature-oriented packages** (`url`, `security`, `analytics`, `common`, `ratelimit`,
  `monitoring`), not layer-oriented at the top level — everything about URLs lives under
  `url/{controller,service,repository,dto,entity}` regardless of layer.
- **PostgreSQL is the single source of truth.** Redis is a lazily-populated read-through
  cache that is allowed to fail without failing the request.

## Request flow (authenticated API)

```mermaid
sequenceDiagram
    participant C as Client
    participant TF as TraceIdFilter
    participant RL as RateLimitFilter
    participant SEC as Security filter chain (JWT)
    participant CTRL as UrlController
    participant SVC as UrlService
    participant DB as PostgreSQL

    C->>TF: HTTP request
    TF->>RL: assign/propagate traceId (MDC)
    RL->>SEC: check rate limit (Redis Lua INCR+EXPIRE)
    SEC->>CTRL: JWT verified, authorities mapped
    CTRL->>SVC: delegate with jwt.subject()
    SVC->>DB: JPA read/write
    SVC-->>CTRL: DTO
    CTRL-->>C: JSON response
```

`RateLimitFilter` is registered manually in `SecurityConfig` via
`addFilterAfter(rateLimitFilter, BearerTokenAuthenticationFilter.class)` — it runs *after*
JWT authentication so it can key authenticated calls by JWT subject and everything else
(including the public redirect) by client IP, in one filter. Registering it as a plain
`@Component` would have caused Spring Boot to also auto-register it as a generic servlet
filter ahead of the whole security chain, running the check twice with the wrong key on
the first pass — this is why `RateLimitFilterConfig` builds it as an explicit `@Bean`
instead.

**Client-IP resolution for anonymous rate limiting.** The prototype uses the socket peer
address (`request.getRemoteAddr()`) for anonymous rate-limit identity and does not trust
arbitrary client-supplied forwarding headers — see
[`ai-evidence/03-rate-limiting.md`](ai-evidence/03-rate-limiting.md) for the bypass this
closed. Arbitrary client-supplied `X-Forwarded-For` must not directly determine rate-limit
identity: with no reverse proxy in front of this service today, nothing overwrites or
strips that header before it reaches the filter, so trusting it would let any caller claim
a different IP on every request. When deployed behind a trusted reverse proxy or load
balancer, client-IP resolution must be configured at the framework/infrastructure boundary
(e.g. Spring's `ForwardedHeaderFilter` with an explicit trusted-proxy allowlist) so only
trusted proxy-generated forwarding information is accepted — not implemented here, since no
such infrastructure exists in this prototype's deployment topology.

## Redirect flow

```text
Client
  |
  v
GET /{shortCode}                         (RedirectController - public, no auth)
  |
  v
UrlService.resolveForRedirect(shortCode)
  |
  v
UrlCacheService.get(shortCode)  -- Redis GET, try/catch, never throws
  |
  +-- HIT  --> validate active/expiry from cached {originalUrl, active, expiresAt}
  |              |
  |              +-- inactive/expired --> 404 / 410
  |              +-- ok --> 302 Location: originalUrl
  |
  +-- MISS or Redis error
         |
         v
      ShortUrlRepository.findByShortCode(shortCode)   -- PostgreSQL
         |
         +-- not found --> 404 URL_NOT_FOUND
         +-- found --> validate active/expiry --> UrlCacheService.put(...) (best-effort)
                          --> 302 Location: originalUrl
                                   |
                                   v
                        ApplicationEventPublisher.publishEvent(ClickRecordedEvent)
                                   (fire-and-forget, see "Analytics" below)
```

Cached payload is `CachedUrl(originalUrl, active, expiresAt)` — a small projection, not
the raw URL string. Caching only the string would still force every redirect (cache hit or
not) back to Postgres just to check `active`/`expires_at`, which defeats the point of
caching the hot path at all.

## Why the redirect controller and the management API are separate

`RedirectController` (`GET /{shortCode}`) and `UrlController` (`/api/v1/urls/**`) are two
separate `@RestController` classes rather than one controller with mixed auth
requirements, for one concrete reason: `SecurityConfig`'s allowlist matches by path
pattern. Keeping the public redirect on its own root-level, single-segment wildcard lets
the security config permit *exactly* `GET /*` for that one purpose, without having to carve
an exception into the authenticated `/api/v1/urls/**` tree or risk a future authenticated
route accidentally being reachable through a permissive top-level rule. It also means the
one deliberately unauthenticated, publicly-reachable endpoint in the whole application is
visually and structurally isolated — a reviewer scanning `SecurityConfig` sees one
`permitAll()` line and can reason about its entire blast radius (any single path segment)
without cross-referencing controller code.

## Database

Single table, `short_url` (Flyway `V1__create_short_url_table.sql`) — see
[`requirements-and-assumptions.md`](requirements-and-assumptions.md) for the full column
list. Key points:

- `short_code` carries a **database `UNIQUE` constraint**
  (`uq_short_url_short_code`). This is the actual concurrency guarantee for short-code
  generation, not application-level checking — see "Short-code generation" below.
- `click_count` is only ever modified through a single atomic
  `UPDATE ... SET click_count = click_count + 1 ...` bulk query
  (`ShortUrlRepository.recordClick`), never through load-mutate-save on the entity.
- `version` (`@Version`) backs JPA optimistic locking, used on the deactivate path only —
  `recordClick` deliberately bypasses it (see "Analytics" below).
- A partial index on `expires_at WHERE expires_at IS NOT NULL` anticipates a future cleanup
  job; no such job exists today (see [`limitations.md`](limitations.md)).

### Short-code generation and collision handling

`ShortCodeGenerator` produces a random Base62 string via `SecureRandom`. A naive
`if (!repository.existsByShortCode(code)) { save(...) }` has a TOCTOU race: two concurrent
requests can both observe "available" in the gap between the check and the write, and both
proceed to insert. The only construct that is atomic across concurrent transactions is the
database `UNIQUE` constraint, so the app treats a constraint violation as an expected,
retryable outcome:

- **Generated codes**: `UrlService.insertWithGeneratedCode` retries up to
  `app.shortcode.max-generation-attempts` (default 5) times with a fresh random code per
  `DataIntegrityViolationException`.
- **Custom aliases**: a collision fails immediately as `409 ALIAS_ALREADY_EXISTS` — the
  caller asked for that specific code, so silently substituting a different one would be
  wrong.

Each insert attempt runs in its own `REQUIRES_NEW` transaction
(`ShortUrlWriter.insertAttempt`), not one shared transaction across the retry loop. After a
constraint violation, JPA typically marks the *current* transaction rollback-only;
retrying inside that same transaction would fail with `UnexpectedRollbackException` at
commit. `REQUIRES_NEW` isolates each attempt. `ShortUrlWriter` also has to be a separate
Spring bean from `UrlService`: calling an `@Transactional` method via
`this.insertAttempt(...)` from within the same class bypasses Spring's proxy, so the
transaction boundary would silently not apply (the classic AOP self-invocation pitfall).

## Redis / caching

See [`risks-and-tradeoffs.md`](risks-and-tradeoffs.md) for the fail-open trade-off in
detail. Summary: `UrlCacheService` wraps a `RedisTemplate<String, Object>` with plain
`get`/`put`/`evict` methods; every method catches all exceptions, logs a warning, and
degrades to "go read Postgres" rather than propagating the failure. Values are serialized
as JSON (`GenericJackson2JsonRedisSerializer` + a `JavaTimeModule`-registered
`ObjectMapper`), readable in `redis-cli`.

`RateLimitService` uses a **separate** `StringRedisTemplate` against the same
`RedisConnectionFactory`, not the JSON-configured one above — the JSON serializer would
JSON-quote the Lua script's numeric `ARGV` seconds value (`"60"` instead of `60`), which
silently breaks the `EXPIRE` call inside the script on every fresh key. This was caught by
`RateLimitServiceRedisIntegrationTest` running against a real Redis, not by inspection.

### Soft-delete and cache eviction: the consistency window, stated honestly

`UrlService.deactivateUrl` does, in order:

```java
entity.setActive(false);
repository.save(entity);      // (1) commits — Spring Data JPA repository calls are
                               //     individually transactional, and deactivateUrl has
                               //     no surrounding @Transactional of its own
cacheService.evict(shortCode); // (2) runs strictly after (1) has committed
```

This was verified directly against the current source while writing this section, not
assumed: `deactivateUrl` carries no `@Transactional` annotation, so `repository.save(...)`
commits in its own transaction before the method continues — eviction already happens
**after** the database commit, which is the safer of the two possible orderings (evicting
before commit would let a concurrent reader repopulate the cache with the still-active row
before the commit even lands).

That ordering does not make the operation atomic, though, and a real — if narrow — window
remains:

- **Concurrent-read window.** Between step (1) committing and step (2) completing, a
  concurrent redirect that reaches Redis first can still get a cache hit on the
  now-stale `{active: true, ...}` entry and momentarily continue serving a URL that has
  already been deactivated in the database. This window is small (the time between two
  sequential in-process calls) and self-heals on the very next cache miss or the next
  eviction, but it is real, not theoretical.
- **Lost-eviction window.** If the process crashes between (1) and (2), or `evict()`
  encounters a transient Redis failure (which it swallows and logs, by design — see
  `UrlCacheService`), the stale cached entry is never removed and continues to serve the
  deactivated URL from cache until its TTL naturally expires (`app.cache.ttl-millis`,
  default 1 hour).

**Chosen prototype behavior:** accept this bounded window rather than engineer it away.
Closing it completely would require distributed cache-invalidation coordination (e.g.
transactional outbox + guaranteed eviction, or a pub/sub invalidation broadcast) that is
disproportionate to what a soft-delete-then-evict operation on a low-frequency endpoint
actually needs. See [`risks-and-tradeoffs.md`](risks-and-tradeoffs.md) for the documented
trade-off and lighter-weight production options (shorter TTL, versioned cache values).

## Authentication

Stateless OAuth2 resource server, JWT/HS256. `AuthController`/`JwtIssuer` mint tokens
locally purely because this assessment has no external IdP — see
[`limitations.md`](limitations.md) and [`security review notes in risks-and-tradeoffs.md`](risks-and-tradeoffs.md)
for why this is explicitly not production auth. `JwtDecoderConfig` builds a `JwtDecoder` by
hand because Spring Boot has no autoconfiguration path for a symmetric (HMAC) secret — only
`jwk-set-uri`/`issuer-uri`/`public-key-location` are autoconfigured. Because the
secret-key builder path skips the validation the `issuer-uri` path would have wired up for
free, `JwtDecoderConfig` explicitly adds two checks that were verified absent (and then
added) in this pass: a startup guard that fails fast if `app.jwt.secret` is under the HS256
minimum (32 bytes) and logs a loud warning if it's still the shipped local-dev placeholder,
and a `JwtIssuerValidator` (alongside the default `JwtTimestampValidator`) so a token's
`iss` claim must match `app.jwt.issuer` — the default secret-key builder only validates
timestamps. With one shared HMAC secret the signature itself remains the primary trust
anchor (only a holder of the secret can produce a valid signature); issuer validation is
inexpensive defense-in-depth on top of that, not the primary guarantee. `JwtAuthConverter` maps
the demo issuer's `roles` claim to `ROLE_*` Spring Security authorities, used only for the
actuator ADMIN gate; ownership checks (owner-vs-admin on a specific resource) are done
explicitly in `UrlService`, not via `@PreAuthorize`, because they require loading the
resource first (there's no annotation shortcut for that), which also keeps them
unit-testable with plain Mockito.

`SecurityConfig` is deny-by-default: every reachable route is allowlisted explicitly, then
`anyRequest().denyAll()`. This is proven, not just asserted, by
`SecurityLockdownIntegrationTest` (`PUT /api/v1/urls/{shortCode}` — a method/path
combination matching no explicit rule — returns `403`, not merely "unauthenticated").

## Analytics — precise async and transaction semantics

This section exists specifically to avoid the common overclaim of "the async listener
shares the redirect's transaction" — it does not, and the two are more loosely coupled
than that framing suggests. Answered as direct questions so nothing is implied rather than
stated.

**1. Is the redirect request itself transactional?**
No. `UrlService.resolveForRedirect` carries no `@Transactional` of its own. Its only DB call
(`repository.findByShortCode`) runs in Spring Data JPA's own per-call transaction
(`SimpleJpaRepository`'s default `@Transactional(readOnly = true)`), which opens and closes
before `resolveForRedirect` returns. There is no single transaction spanning the whole
redirect request.

**2. When is the event published?**
Immediately before `resolveForRedirect` returns — `eventPublisher.publishEvent(new
ClickRecordedEvent(shortCode, Instant.now()))` is the last thing it does.

**3. Does the async listener run in another thread?**
Yes. `ClickEventListener.onClickRecorded` is annotated `@Async @Transactional @EventListener`.
Because it is `@Async`, Spring's `AsyncExecutionInterceptor` hands the invocation off to
`analyticsExecutor` (a dedicated `ThreadPoolTaskExecutor`, core 2 / max 4 / queue 500,
configured in `AsyncConfig`), and **`publishEvent` returns immediately**, without waiting for
the listener to run. The redirect's HTTP response is already being written before the click
is (usually) even recorded.

**4. Does it inherit the publisher's transaction?**
No — and there wasn't one to inherit in the first place (see Q1). Even if there had been,
Spring's transaction synchronization is thread-local; running on a different thread means no
transaction context propagates regardless.

**5. Does it start its own transaction?**
Yes. The `@Transactional` on `onClickRecorded` starts a brand-new, independent transaction
on the executor thread, scoped only to that method's own work.

**6. Can analytics failure cause redirect failure?**
No. If `recordClick` throws (e.g. a transient DB error), the exception is caught by the
`AsyncUncaughtExceptionHandler` registered in `AsyncConfig` and logged — it cannot propagate
back to the already-returned HTTP response. Redirect success never depends on analytics
success.

**7. Can analytics events be lost if the application process terminates?**
Yes. Spring's in-process `ApplicationEventPublisher` is **not durable** — the event exists
only as an in-memory object handed to a thread pool. If the process crashes or is forcibly
killed after `resolveForRedirect` returns (redirect already served to the client) but before
`analyticsExecutor` picks up and completes that task, the click is never recorded and there
is no queue or log to replay it from. Graceful shutdown (`server.shutdown: graceful`,
`spring.lifecycle.timeout-per-shutdown-phase: 20s`) reduces this window during a normal
`SIGTERM` by giving in-flight tasks time to finish, but does not eliminate it for a hard
kill (`SIGKILL`, OOM, host failure). This is an accepted trade-off for this assessment
prototype's scope — analytics-event durability was never a stated requirement, and the
redirect itself is never at risk (see Q6) — not an oversight. A durable pipeline is a
documented production-evolution direction (see Q8), not something this codebase implements.

**8. What happens when the executor queue is saturated?**
`analyticsExecutor` uses `ThreadPoolExecutor.CallerRunsPolicy` as its rejection handler.
Below saturation (fewer than `4 active + 500 queued` tasks), analytics genuinely never
touches the redirect thread. *Above* that saturation point, a new click-recording task runs
synchronously **on the thread that called `publishEvent`** — the request-handling thread,
for a redirect. **Under normal capacity analytics runs asynchronously; under executor
saturation, `CallerRunsPolicy` may execute the task on the request thread, introducing
redirect latency.** This is a deliberate "degrade gracefully, don't drop the click" choice,
not an oversight — but it means "async never blocks the redirect" is conditional on staying
under executor capacity, not an unconditional guarantee. At real scale this in-process
executor is exactly the seam where a Kafka/SQS/Kinesis consumer would replace it:

```text
Redirect → Kafka / SQS / Kinesis → Analytics consumer → Analytics store
```

(Documented as a production-evolution direction only — not implemented; no broker is
introduced in this codebase.)

**9. Are click increments atomic under concurrency?**
Yes. `recordClick` is a single atomic bulk `UPDATE ... SET click_count = click_count + 1`,
not load-mutate-save — this is what actually prevents lost updates under concurrent
redirects for the same short code, independent of any transaction-boundary question above.
Proven under real concurrency by `ShortUrlRepositoryConcurrencyIntegrationTest` (50
concurrent `recordClick` calls against one row → `click_count == 50` in that run, no losses
observed). If the row was deleted between the redirect and the async update running,
`recordClick` affects 0 rows; `ClickEventListener` logs a warning and does not throw —
covered by `ClickEventListenerTest`.

### What `click_count` actually means

Given points 7 and 8 above, `click_count` is not an infallible ledger of every redirect ever
served:

> `click_count` represents successfully persisted redirect-analytics events, recorded
> asynchronously and best-effort — not a real-time or absolutely guaranteed count of every
> redirect ever issued. A redirect is always served correctly to the client regardless of
> whether its click was ultimately recorded; the two are decoupled by design (see Q6). The
> gap between "redirects served" and "clicks recorded" is expected to be at or near zero
> under normal operation and is not currently measured or alerted on — see
> [`limitations.md`](limitations.md).

## Error handling

`GlobalExceptionHandler` (`@RestControllerAdvice`) maps every exception type the app can
throw to a consistent `{code, message, timestamp, traceId, path}` body
(`ErrorResponse`) with the HTTP status derived from `ErrorCode`. Domain exceptions
(`ApiException` subclasses — `UrlNotFoundException`, `ForbiddenException`,
`AliasAlreadyExistsException`, `UrlExpiredException`, `ShortCodeGenerationException`,
`InvalidUrlException`) each carry their own `ErrorCode`. Framework exceptions
(`MethodArgumentNotValidException`, `ConstraintViolationException`,
`HandlerMethodValidationException`, `HttpMessageNotReadableException`,
`AuthenticationException`, `AccessDeniedException`, `DataIntegrityViolationException`,
`ObjectOptimisticLockingFailureException`) are each mapped explicitly. A catch-all
`@ExceptionHandler(Exception.class)` covers anything else as `500 INTERNAL_ERROR`.

**Fixed during this engineering pass**: `NoResourceFoundException` — thrown by Spring's
static-resource fallback handler whenever a request clears security but matches no
controller or actuator mapping at all (e.g. an actuator endpoint not listed in
`management.endpoints.web.exposure.include`) — was previously falling through to the
generic catch-all and being reported as `500 INTERNAL_ERROR` instead of the `404` it
actually is. A dedicated handler now maps it to `404 NOT_FOUND`. Found by
`SecurityLockdownIntegrationTest` actually hitting `/actuator/env` as an admin, not by
inspection. See [`ai-engineering-log.md`](ai-engineering-log.md) for how this was
diagnosed.

## Observability

- `TraceIdFilter` (highest filter precedence) assigns/reuses an `X-Trace-Id`, puts it in
  MDC, and echoes it back on the response — every log line and every `ErrorResponse` can be
  correlated to one request without ever exposing internals to the client.
- `/actuator/health` is public; everything else under `/actuator/**` requires
  `ROLE_ADMIN`, and only `health` is even exposed via
  `management.endpoints.web.exposure.include` — so most of the actuator surface 404s
  regardless of role (proven by `SecurityLockdownIntegrationTest`).
- Redis health is included (`management.health.redis.enabled: true`) — a Redis outage is
  visible in `/actuator/health` even though it doesn't fail requests.
- `org.springframework.security` logging is capped at `WARN` specifically to avoid
  framework debug-level logging of request/token internals; the JWT itself is never logged.

## Configuration

Fully externalized via `app.*` in `application.yml`, bound to `AppProperties` (a
`@ConfigurationProperties`-annotated record, constructor-bound, discovered via
`@ConfigurationPropertiesScan`). Every value has a local-dev default matching
`docker-compose.yml`, overridable by environment variable — nothing sensitive is
hardcoded outside of the explicitly-flagged local-dev JWT secret fallback (see
[`risks-and-tradeoffs.md`](risks-and-tradeoffs.md)).
