# Requirements and Assumptions

## Explicit assignment requirements

These are the things the original spec asked for directly, with no interpretation needed:

| # | Requirement | Where implemented |
|---|---|---|
| 1 | Create a short URL for a destination, authenticated, owner from JWT `sub` | `POST /api/v1/urls`, `UrlController.create`, `UrlService.createShortUrl` |
| 2 | Retrieve URL metadata by short code | `GET /api/v1/urls/{shortCode}`, `UrlController.getDetails` |
| 3 | Deactivate (soft-delete) a short URL, owner or admin only | `DELETE /api/v1/urls/{shortCode}`, `UrlService.deactivateUrl` |
| 4 | Report click analytics (count, last accessed), owner or admin only | `GET /api/v1/urls/{shortCode}/analytics`, `UrlService.getAnalytics` |
| 5 | Public redirect by short code | `GET /{shortCode}`, `RedirectController.redirect` |
| 6 | 302 (not 301) redirect | `RedirectController` returns `HttpStatus.FOUND` |
| 7 | Redis-first lookup, PostgreSQL fallback | `UrlCacheService` + `UrlService.resolveForRedirect` |
| 8 | Persistent, real database (not just in-memory) | PostgreSQL + Flyway migration `V1__create_short_url_table.sql` |
| 9 | Authenticated creation, ownership tracked | JWT `sub` → `owner_id` column |
| 10 | Real test suite, not solely H2 | Testcontainers PostgreSQL + Redis throughout (`AbstractIntegrationTest`) |

## Engineering assumptions / design choices

The spec deliberately left several things open. Per the assessment's own instruction not
to guess silently, each of these is documented here with its reasoning rather than buried
in code.

| Area | Assumption | Reasoning |
|---|---|---|
| **Authentication provider** | The service issues its own JWTs via `POST /api/v1/auth/token`, signed and verified with a shared HMAC secret (`JwtIssuer`/`JwtDecoderConfig`). | No external IdP was specified and standing one up is out of scope for a 2–3 day prototype. Keeps the API exercisable end-to-end (curl, tests) with no extra infrastructure. **Explicitly not production auth** — see [`limitations.md`](limitations.md). |
| **URL expiration** | Optional (`expiresAt` nullable). No expiry means the link never expires. | The spec's example request includes `expiresAt` but doesn't mandate it; forcing every link to expire would be an unjustified constraint the spec never asked for. |
| **Custom aliases** | Optional, 3–20 chars of `[A-Za-z0-9_-]`. Colliding with an existing alias is a hard `409`, never silently retried with a different code. | A user-chosen alias is a deliberate choice by the caller; silently substituting a different code on collision would violate that intent. |
| **301 vs 302** | 302 (temporary), as explicitly required. | A short link's destination can change (deactivation), so caching the redirect permanently in browsers/CDNs (301) would be actively wrong, independent of the spec calling it out. |
| **Duplicate destination URLs** | Allowed — creating the same destination twice yields two different short codes, no dedup. | No uniqueness constraint was requested on `original_url`; de-duplicating would mean two unrelated owners "sharing" analytics for a URL neither fully controls. |
| **GET details vs GET analytics** | Details is available to *any authenticated user* and deliberately excludes `clickCount`/`lastAccessedAt`; analytics is owner/admin-only. | The spec states these as two distinct access levels. Including click stats in the wide-access details endpoint would leak owner-only data through a different door. |
| **`ownerId` on GET details** | Removed from `UrlDetailsResponse` in this pass (previously present). | `GET /api/v1/urls/{shortCode}` is deliberately reachable by any authenticated user, not just the owner. Returning `ownerId` there let any authenticated user learn who created an arbitrary short link just by knowing its code — the same information-disclosure reasoning already applied to click stats, just missed for this field originally. Verified low-risk to remove: exactly one test asserted on it, no README example depended on it, no other consumer referenced it. See [`ai-engineering-log.md`](ai-engineering-log.md). |
| **Deactivated vs missing** | A deactivated (`active=false`) short code returns the same `404 URL_NOT_FOUND` as one that never existed. | Avoids leaking "this code used to exist" to unauthenticated callers on the public redirect path. |
| **Redis caching strategy** | Explicit cache-aside (`UrlCacheService`), not `@Cacheable` annotations; fails open (falls back to Postgres) on any Redis error. | The "gracefully continue if Redis is down" requirement needs custom failure handling that fights the declarative annotation model — you'd need a custom `CacheErrorHandler` anyway, plus custom active/expiry logic against cached data either way. |
| **Rate limiting** | Fixed-window counter (60/min authenticated, 30/min anonymous by default), Redis-backed, keyed by JWT subject or client IP, fails open if Redis is unreachable. | No rate-limiting requirement was specified beyond the error-code list, but abuse protection on a public redirect endpoint is a reasonable, low-cost default. See [`ambiguous-scenario.md`](ambiguous-scenario.md) for the full reasoning — this was treated as the assessment's intentionally-ambiguous "prevent abuse" case. |
| **Soft deletion** | `active` boolean flag, row never physically removed. | Preserves the audit trail and lets analytics/details still resolve the row internally (e.g. for the "was this ever a real code" question) without violating the "not found" contract externally. |
| **Optimistic locking** | `@Version` on `ShortUrl`, applied to the deactivate path. | Protects against lost updates if a resource is modified concurrently (e.g. racing deactivate calls); mapped to `409 CONCURRENT_MODIFICATION` rather than a generic 500. Deliberately *not* used for `click_count` — see [`architecture.md`](architecture.md#analytics--precise-async-and-transaction-semantics). |
| **Reserved-alias denylist** | Custom aliases can't be `api`, `actuator`, `swagger-ui`, `v3`, `favicon.ico`, `auth`, `error`. | `GET /{shortCode}` is a public, single-segment wildcard; none of today's routes are single-segment, but a cheap, permanent denylist closes the gap against a custom alias ever shadowing a real route. |
