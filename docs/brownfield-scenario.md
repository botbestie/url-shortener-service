# Brownfield Scenario: Adding Redis Caching to the Redirect Path

Chosen over the other candidates (custom aliases, expiration, analytics, rate limiting)
because it's the one enhancement that required touching an already-correct, already-tested
code path (`UrlService.resolveForRedirect`) without breaking its existing contract, and
because "gracefully degrade when a dependency fails" is a reliability requirement that
can't be bolted on superficially — it has to be reasoned through against the existing
persistence-only implementation.

## 1. Existing system behavior (before this change)

`GET /{shortCode}` → `RedirectController.redirect` → `UrlService.resolveForRedirect`
→ `repository.findByShortCode(shortCode)` → check `active`/`expires_at` → 302 or 404/410.
Correct, fully tested, but every redirect — the highest-traffic endpoint by construction —
pays a full PostgreSQL round trip, including the two boolean/timestamp checks.

## 2. New requirement

Add a cache in front of the redirect lookup so a cache hit avoids the database entirely,
**without** changing the endpoint's external contract (still 302/404/410, same conditions)
and **without** letting a cache outage take the redirect endpoint down — Redis must never
become a second source of truth or a second point of failure for a request that Postgres
could otherwise have served.

## 3. Impacted modules

- New: `UrlCacheService`, `CachedUrl`, `RedisConfig`.
- Modified: `UrlService.resolveForRedirect` (cache-check-then-fallback logic),
  `UrlService.deactivateUrl` (cache eviction on soft-delete).
- Unchanged: `RedirectController`, `ShortUrlRepository`, the entity, the migration —
  the caching layer sits entirely inside `UrlService`/`UrlCacheService`, invisible to
  everything above and below it.

## 4. API impact

**None.** Response codes, headers, and body shape are identical whether a request is
served from cache or from Postgres. This was a hard constraint, not a nice-to-have — a
caching layer that changes observable behavior isn't a transparent cache.

## 5. DB impact

**None.** No schema change. PostgreSQL remains the only source of truth; the cache is
populated *from* read results, never the other way around.

## 6. Cache impact

- New Redis key space: `shorturl:{shortCode}` → JSON-serialized `CachedUrl(originalUrl,
  active, expiresAt)`.
- TTL from `app.cache.ttl-millis` (default 1 hour).
- Populated lazily on a cache miss (read-through), evicted explicitly on deactivate
  (write-side invalidation) — no cache warming, no background refresh.
- **What's cached is a projection, not the raw string.** Caching only `originalUrl` would
  mean every redirect — cache hit or not — still needs a Postgres round trip just to check
  `active`/`expires_at`, defeating the purpose. Caching the three fields needed to make the
  full redirect decision lets a hit skip the database entirely.

## 7. Test impact

- `UrlServiceTest` gained cache-hit, cache-miss-populates-cache, and (implicitly, since the
  service never calls Redis directly) cache-failure-equivalent paths, all via a mocked
  `UrlCacheService`.
- New integration test: `RedisFallbackIntegrationTest` — points Redis at a port nothing
  listens on and proves create+redirect still work end-to-end through Postgres alone. This
  is the test that actually validates the "never take the endpoint down" requirement,
  rather than just asserting it in a code comment.
- `UrlLifecycleIntegrationTest` was extended to redirect twice — first hits Postgres and
  populates the cache, second is a genuine cache hit — against a real Redis Testcontainer.

## 8. Compatibility concerns

- **Stale cache after deactivation.** Without explicit eviction, a soft-deleted URL would
  keep redirecting successfully from cache until its TTL expired — silently violating the
  delete contract. Resolved by calling `cacheService.evict(shortCode)` synchronously inside
  `deactivateUrl`, before returning `204`.
- **Redis down at startup vs. at request time.** Spring Data Redis's Lettuce client
  connects lazily, so a Redis outage doesn't prevent the application from starting at all
  — it only surfaces per-request, inside `UrlCacheService`'s try/catch. Confirmed by
  `RedisFallbackIntegrationTest`, which never stands up a real Redis container.

## 9. AI assistance

*AI suggestion (first pass):* use Spring's `spring.cache.type: redis` +
`@Cacheable`/`@CacheEvict` annotations for a declarative implementation.
*Why it was abandoned:* the annotation-driven approach has no clean hook for "on any Redis
failure, silently continue without cache" — implementing that would require a custom
`CacheErrorHandler` anyway, and you'd still need imperative code for the active/expiry
check against cached data (an annotation can't express "cache this record, but validate two
of its fields before trusting it"). The explicit `UrlCacheService` ended up simpler than
fighting the abstraction, and is directly unit-testable with Mockito without a Spring
context.

## 10. Engineer corrections/decisions

- **Rejected:** failing the redirect request when Redis is unreachable. A cache is an
  optimization; a request that Postgres could have served correctly must not fail just
  because an optimization layer is unavailable.
- **Accepted:** caching a `{originalUrl, active, expiresAt}` projection instead of the raw
  URL string, once it became clear a string-only cache wouldn't actually remove the
  Postgres round trip from the hot path.
- **Accepted:** removing the abandoned `spring.cache.*` block from `application.yml` after
  switching away from the annotation-driven approach, rather than leaving stale
  configuration behind.

## 11. Validation

`RedisFallbackIntegrationTest` and `UrlLifecycleIntegrationTest` both pass against real
Testcontainers (see [`testing-strategy.md`](testing-strategy.md)); `./gradlew test` run and
confirmed green as part of this engineering pass (see
[`final-engineering-summary.md`](final-engineering-summary.md) for the full results).
