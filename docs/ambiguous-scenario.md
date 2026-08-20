# Ambiguous Requirement Scenario: "Prevent abuse of the URL shortening service"

Treated deliberately as underspecified — the assessment gives no rate numbers, no scope,
no policy for degraded dependencies. This document lays out the questions that requirement
raises, the assumptions actually encoded in `RateLimitService`/`RateLimitFilter`, and why
those choices are defensible for a prototype without pretending they're the only correct
answer.

## Open questions

- **What constitutes abuse?** Scraping every possible short code (enumeration)? Creating
  large volumes of short URLs? Hammering the redirect endpoint? Credential stuffing against
  the token endpoint? These require different countermeasures — the implementation picks
  one (request-rate abuse) and is explicit about not addressing the others.
- **Rate limited per user, token, API key, or IP?** These aren't equivalent: per-IP
  penalizes shared NAT/corporate egress; per-token requires every caller to authenticate,
  which the public redirect endpoint explicitly must not require.
- **Which endpoints are limited?** All of them uniformly, or just the public/high-risk
  ones?
- **What rate is "normal"?** No number was given; any default is a guess until real traffic
  data exists.
- **What happens if Redis (the rate-limit store) is unavailable?** Block everything (safe
  but self-inflicted denial of service) or allow everything (available but temporarily
  unprotected)?
- **Are redirects rate limited?** The highest-traffic, most abuse-prone endpoint by
  construction — but also the one endpoint that must stay public and fast.
- **Should authenticated and anonymous clients be treated differently?** An authenticated
  caller is at least identifiable and revocable (their token can be invalidated); an
  anonymous one is not.

## Assumptions encoded in the existing implementation

| Question | Answer implemented | Where |
|---|---|---|
| What constitutes abuse (for this feature) | Excess request rate per caller, per minute — not content-based, not behavioral | `RateLimitService`, `RateLimitFilter` |
| Keying | Authenticated requests are rate-limited using the JWT subject (`user:{sub}`). Anonymous requests use the socket peer address returned by `request.getRemoteAddr()` (`ip:{addr}`) — client-supplied `X-Forwarded-For` is intentionally not trusted in this directly-exposed prototype because it can be spoofed | `RateLimitFilter.doFilterInternal`, `RateLimitFilter.clientIp` |
| Which endpoints | All of them except `/actuator/**` (`shouldNotFilter`) — including the public redirect, since it's the highest-risk endpoint precisely because it needs no auth | `RateLimitFilter` |
| Rate | 60 req/min authenticated, 30 req/min anonymous, both configurable (`RATE_LIMIT_AUTHENTICATED_PER_MINUTE`, `RATE_LIMIT_ANONYMOUS_PER_MINUTE`) | `application.yml`, `AppProperties.RateLimit` |
| Redis unavailable | **Fail open** — the request is allowed, not blocked | `RateLimitService.checkAndIncrement` catch block |
| Redirects rate limited | Yes, same as any other endpoint, keyed by IP since it's unauthenticated | `RateLimitFilter` has no redirect-specific carve-out |
| Authenticated vs. anonymous treatment | Different limits (60 vs. 30/min) and different keys (subject vs. IP) | `AppProperties.RateLimit`, `RateLimitFilter` |

Algorithm: fixed-window counter via a single atomic Redis Lua script (`INCR` +
conditional `EXPIRE`), not a sliding window or token bucket — see
[`risks-and-tradeoffs.md`](risks-and-tradeoffs.md) for the boundary-burst limitation this
implies. Implemented as a hand-written Lua script over the existing Redis connection rather
than a library like Bucket4j, specifically to avoid introducing a second Redis client with
its own connection-failure behavior that could undermine the "Redis down degrades
gracefully" story already established for the URL cache (`UrlCacheService`) — one failure
mode to reason about, not two.

## Redirect availability vs. URL-creation abuse protection — these are not the same problem

The current implementation applies one fail-open policy uniformly to every endpoint, but
the two dominant use cases actually justify different failure policies, and a production
deployment should not necessarily treat them the same:

- **Redirect (`GET /{shortCode}`).** Public, unauthenticated, and — for any link that's
  actually been shared — the endpoint real users depend on working. **Prototype decision:
  rate limiting fails open during Redis outages to preserve service availability** here.
  Trade-off: abuse protection (scraping/enumeration throttling) is temporarily weakened
  while Redis is unavailable, but a legitimate click on a shared link is never blocked by a
  cache-layer outage. This mirrors the same fail-open contract already used for
  `UrlCacheService` on this same endpoint.
- **URL creation (`POST /api/v1/urls`) and the demo token endpoint
  (`POST /api/v1/auth/token`).** Authenticated, lower legitimate-traffic volume, and the
  actual target of the abuse this feature exists to prevent (bulk link creation, credential/
  token abuse). Failing open here during a Redis outage means an attacker who can *induce or
  time* a Redis disruption gets unlimited creation/token-issuance for the duration — a
  meaningfully worse trade than a temporarily-unprotected redirect. **This is not fixed in
  the current implementation** (both endpoints share the same `RateLimitFilter` and the same
  fail-open policy) — flagged here as a deliberate, documented gap rather than silently
  left as if the uniform policy were the obviously-correct choice for every endpoint.

## Why this is reasonable for a prototype

- **Fail-open, not fail-closed.** A rate limiter whose backing store is unavailable and
  responds by blocking every request turns an availability problem in a *secondary*
  system (Redis) into an outage of the *primary* one (the API). For a demo/prototype scale
  service, "temporarily unprotected because Redis is down" is a far better failure mode
  than "completely down because Redis is down" — consistent with the same fail-open
  contract already chosen for `UrlCacheService`.
- **Redirects included, not exempted.** The redirect endpoint is unauthenticated and is
  the natural target of scraping/abuse; exempting it from rate limiting to "keep it fast"
  would defeat the point of having abuse protection at all.
- **IP-based anonymous keying is coarse but cheap.** It doesn't stop a determined attacker
  rotating IPs, but it's zero-additional-infrastructure and blocks the unsophisticated
  case, which is the right cost/benefit trade for a 2–3 day prototype.

## What would change in production

- **Gateway-level rate limiting** (API gateway / WAF / CDN edge) as the first line of
  defense, independent of this service's own process and its own Redis dependency —
  removes the single point of failure where "Redis is down" and "rate limiting is off" are
  the same event.
- **A local (in-process) fallback limiter** for the window during which Redis is
  unreachable, so the service degrades to *per-instance* limiting rather than *no* limiting
  — weaker than the distributed limit, but not equivalent to having none.
- **A distributed sliding-window or token-bucket implementation**, not fixed window, to
  remove the up-to-2x boundary-burst tolerance (see
  [`risks-and-tradeoffs.md`](risks-and-tradeoffs.md)) and to give smoother backpressure than
  a hard per-minute cliff.
- **Fail-closed behavior for selected high-risk mutation endpoints** — specifically URL
  creation and token issuance, per the redirect-vs-creation distinction above — rather than
  the uniform fail-open policy the current prototype applies to every endpoint.
- **Real abuse detection beyond request rate** — anomaly detection on creation patterns,
  CAPTCHA on the token endpoint, per-account quotas, IP reputation — none of which is
  "prevent abuse" in the narrow rate-limiting sense this implementation addresses.
- **Rate limits derived from real traffic data**, not a reasonable-sounding default.
- **Trusted-proxy-aware client identification.** When deployed behind a trusted load
  balancer or reverse proxy, client-IP resolution should be configured at the
  infrastructure/framework boundary (e.g. Spring's `ForwardedHeaderFilter` with an explicit
  trusted-proxy allowlist) so only proxy-generated forwarding headers are trusted — not
  implemented here, since no such infrastructure sits in front of this prototype today. See
  [`risks-and-tradeoffs.md`](risks-and-tradeoffs.md) for the `X-Forwarded-For` trust issue
  found and fixed in this pass.
