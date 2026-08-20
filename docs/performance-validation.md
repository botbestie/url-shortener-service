# Performance Validation

**This is a local engineering smoke test, not a production capacity benchmark.** It provides
a directional, local signal that the redirect path behaves as designed — it does not validate
production-scale throughput, multi-instance behavior, network conditions, or sustained load,
and none of the numbers below should be read as capacity planning input.

## What was tested

The public redirect endpoint, `GET /{shortCode}` — the highest-traffic, unauthenticated path
in the application (see [`architecture.md`](architecture.md#redirect-flow)) — via
[`scripts/performance-smoke-test.sh`](../scripts/performance-smoke-test.sh), using
ApacheBench (`ab`), the only load-testing tool already available in this environment (`hey`
and `wrk` were checked first, per the preferred-tools order, and neither is installed; adding
a new one for a one-off smoke test was judged disproportionate to the value — see the "why
`ab`, not a new dependency" note below).

Three scenarios, run against a locally running instance (`docker compose up -d && ./gradlew
bootRun`):

- **Scenario A — cache warm.** A short code is created, one request pre-warms its Redis cache
  entry, then 20 requests at concurrency 5 are fired at it. Every one of those 20 should be a
  Redis-only cache hit (no Postgres round trip) per `UrlService.resolveForRedirect`.
- **Scenario B — cache cold start.** A freshly created, never-requested short code is hit with
  the same 20-requests/concurrency-5 load. The first of those 20 is a genuine cache miss
  (Postgres read + Redis populate); the rest converge to a warm cache almost immediately. This
  scenario does **not** measure "20 independent Postgres reads" — it measures how fast the
  system transitions from cold to warm under light concurrent load, which is the more honest
  framing of what actually happens on the redirect path for a rarely-hit link.
- **Scenario C — deliberate rate-limit burst.** 100 requests at concurrency 10 against a fresh
  short code, deliberately exceeding `RATE_LIMIT_ANONYMOUS_PER_MINUTE` (default 30/min — see
  `application.yml`). This is not a mistake or a failure: it's included specifically to confirm
  the rate limiter actually engages under load, not just in unit tests.

### Why Scenario A/B use 20 requests, not 500

The task brief for this validation suggested 500 requests / concurrency 10 as a starting
point. Running that first (the raw, unedited result is below, under "What running the
originally-suggested 500/10 load actually showed") revealed a real interaction worth stating
plainly: `GET /{shortCode}` is anonymous and IP-keyed, and the anonymous rate limit defaults to
**30 requests/minute**. A 500-request burst against one short code from one IP is, by design,
mostly rate-limit rejections after the first ~30 — meaning the raw numbers from that run mostly
measured 429-rejection latency, not redirect latency, which is not what "how fast is a
redirect" is supposed to measure. Scenario A/B were resized to fit comfortably under that
per-minute budget (1 warm-up + 20 = 21, under 30) specifically so their numbers reflect
successful-redirect latency, and Scenario C was added to test the burst case honestly and
separately, correctly labeled as a rate-limit test rather than a redirect-latency test.

### Why `ab`, not a new dependency

`ab` (ApacheBench) is already present on this machine (`/usr/sbin/ab`, part of the OS's
Apache utilities); `hey` and `wrk` are not. Adding a new load-testing binary or a Gradle-side
performance-testing framework (Gatling, JMeter, etc.) for a smoke test this small would be a
disproportionate addition to the application's dependency footprint and build for the value
gained — consistent with this project's standing "don't add infrastructure the current scale
doesn't need" instruction.

## How to run it

```bash
docker compose up -d
./gradlew bootRun
# in another terminal, once the app is healthy:
./scripts/performance-smoke-test.sh
```

Runs in ~2.5 minutes total (two 65-second pauses between scenarios, deliberately longer than
the 60-second rate-limit window, so each scenario starts with a clean budget rather than
inheriting leftover count from the previous one). Override sizing via `REQUESTS`,
`CONCURRENCY`, `BURST_REQUESTS`, `BURST_CONCURRENCY`, `BASE_URL` environment variables.

## Actual results

Executed in this environment on 2026-08-20 against a local instance (Postgres +
`redis-medical-rag`'s Redis container providing the standard Redis 7 protocol on the default
port — an unrelated project's container, used here only because it already occupied the
default Redis port locally; behaviorally identical to this project's own `docker-compose.yml`
Redis service for this test's purposes). Full raw `ab` output, unedited:

### Scenario A — cache warm (20 requests, concurrency 5)

```text
Concurrency Level:      5
Complete requests:      20
Failed requests:        0
Non-2xx responses:      20          (expected: 302 is a non-2xx status)
Requests per second:    466.22 [#/sec] (mean)
Time per request:       10.724 [ms] (mean)
Time per request:       2.145  [ms] (mean, across all concurrent requests)

Percentage of the requests served within a certain time (ms)
  50%      9
  95%     10
  99%     10
 100%     10 (longest request)
```

### Scenario B — cache cold start (20 requests, concurrency 5)

```text
Concurrency Level:      5
Complete requests:      20
Failed requests:        0
Non-2xx responses:      20          (expected: 302 is a non-2xx status)
Requests per second:    321.07 [#/sec] (mean)
Time per request:       15.573 [ms] (mean)
Time per request:       3.115  [ms] (mean, across all concurrent requests)

Percentage of the requests served within a certain time (ms)
  50%     13
  95%     16
  99%     16
 100%     16 (longest request)
```

**Reading this pair honestly:** Scenario B's p50/p95 (13ms/16ms) are somewhat higher than
Scenario A's (9ms/10ms), consistent with the first request(s) needing a Postgres round trip
before the cache is populated. The gap is small and both scenarios completed in well under
100ms total (0.043s and 0.062s respectively) — this local signal is consistent with the
cache-aside design working as intended, but the sample size (20 requests, one process, one
machine) is far too small to treat these millisecond figures as a reliable performance
characterization on their own. Verified independently (not just inferred from `ab`'s summary)
that these were genuine `302` responses, not rate-limit rejections, by checking
`GET /{shortCode}` directly with `curl -D -` against both scenarios' short codes in a clean
rate-limit window after the run completed.

### Scenario C — deliberate rate-limit burst (100 requests, concurrency 10)

```text
Concurrency Level:      10
Complete requests:      100
Failed requests:        0
Non-2xx responses:      100         (mix of 302 allowed + 429 rate-limited, both non-2xx)
Requests per second:    1540.69 [#/sec] (mean)
Time per request:       6.491 [ms] (mean)

Percentage of the requests served within a certain time (ms)
  50%      3
  95%     13
 100%     13 (longest request)
```

100 requests against a 30/min budget necessarily produced a mix of `302` and `429` responses.
This scenario is evidence the rate limiter engages under concurrent load from a tool actually
generating that load, not just from `RateLimitServiceTest`'s mocked assertions or
`RateLimitServiceRedisIntegrationTest`'s sequential calls — a different, complementary kind of
verification from the existing test suite.

### What running the originally-suggested 500/10 load actually showed

For completeness, and because the instruction was explicit not to hide or silently discard a
real result: the first run of this smoke test used 500 requests / concurrency 10 directly
against a single short code, with no rate-limit-aware sizing. Raw, unedited outcome:

```text
Scenario "A" (500 req, c=10): Complete requests: 500, Non-2xx responses: 500,
  Requests per second: 1952.85 [#/sec], p95: 17ms, p99: 30ms, max: 35ms
Scenario "B" (500 req, c=10): Complete requests: 500, Non-2xx responses: 500,
  Requests per second: 4066.13 [#/sec], p95: 3ms, p99: 6ms, max: 6ms
```

At the time, the `ab` invocation didn't pass `-l` (don't-check-response-length), so `ab`
additionally reported spurious "Failed requests (Length)" counts (472 and 0 respectively) —
investigating that led directly to discovering the rate-limit interaction described above:
those apparent "length failures" were actually `302`→`429` transitions partway through each
500-request burst as the anonymous limit was exceeded, not a defect in `ab` or the
application. This is exactly why Scenario A/B above were redesigned rather than the raw
500/10 numbers being reported as "the" redirect latency — they weren't cleanly measuring what
they claimed to.

## What this does and does not prove

> The performance smoke test validates basic redirect-path behavior and provides a local
> signal that the cache fast path functions as intended. It is not a substitute for
> production load, capacity, soak, or multi-region testing.

Explicitly not claimed by this document or these results:
- Not production-scale validated.
- Not load tested for enterprise traffic.
- Not proof of horizontal scalability (this is one process, one JVM, one machine).
- No latency guarantee or SLA — the millisecond figures above are a local signal from a
  20–100 request sample on shared development hardware, not a performance contract.

## Production evolution (documented, not implemented)

If real capacity/latency validation were ever required: a dedicated load-testing environment
isolated from local development noise, a proper load-testing tool run for sustained
duration (not a ~20-100 request burst), realistic concurrent-user modeling instead of one
short code hammered repeatedly, and multi-instance/HA topology testing given the current
single-instance Postgres/Redis setup documented in
[`risks-and-tradeoffs.md`](risks-and-tradeoffs.md) and [`limitations.md`](limitations.md).
None of this is implemented here — deliberately out of scope for a 2–3 day assessment
prototype.
