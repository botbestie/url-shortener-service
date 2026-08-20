# Evidence: Test Debugging

**Evidence basis:** Directly evidenced — three real failures, in this session, each with
its actual stack trace inspected before being fixed.

## Task

Add tests for previously-uncovered behavior (actuator lockdown, deny-by-default,
click-count concurrency) and get them passing for the right reason, not by adjusting
assertions to match whatever the first run produced.

## Failure 1: `SecurityLockdownIntegrationTest.actuatorHealthIsPublic` — 503, expected 200

**AI recommendation (first attempt):** point Redis at an unreachable port in this test
class, reusing the same technique as `RedisFallbackIntegrationTest`, to isolate the security
filter chain from any real dependency.

**Result:** `/actuator/health` returned `503 DOWN`, not `200`. Actual response body:
`{"status":"DOWN","groups":["liveness","readiness"]}`. This is *correct* application
behavior (`management.health.redis.enabled: true`, and Redis genuinely was unreachable) —
but wrong for what this specific test needed to prove, which was "is this endpoint publicly
reachable," not "is the whole system healthy."

**Engineer decision:** the test's setup was wrong, not the application. Rejected the
unreachable-Redis approach for this test; switched to a real Redis Testcontainer (the same
pattern `UrlLifecycleIntegrationTest` already uses).

**Validation:** rerun after the fix: `200`.

## Failure 2: `SecurityLockdownIntegrationTest.nonHealthActuatorPassesSecurityForAdminButOnlyHealthIsActuallyExposed` — 500, expected 404

**Context:** an admin-authenticated request to `/actuator/env` (not exposed, per
`management.endpoints.web.exposure.include: health`).

**Investigation:** extracted the actual `system-out` log from the JUnit XML report rather
than guessing. Found:

```
ERROR c.e.s.c.e.GlobalExceptionHandler - Unhandled exception on /actuator/env
org.springframework.web.servlet.resource.NoResourceFoundException: No static resource actuator/env.
	at org.springframework.web.servlet.resource.ResourceHttpRequestHandler.handleRequest(...)
```

**Root cause:** `GlobalExceptionHandler`'s catch-all `@ExceptionHandler(Exception.class)`
had no specific handler for `NoResourceFoundException`, so Spring's static-resource fallback
exception — which normally auto-converts to `404` — was instead caught by the catch-all and
reported as a generic `500`.

**Engineer decision:** this is a real product bug, not a test-authoring mistake (unlike
Failures 1 and 3). Fixed with a dedicated handler mapping to a new `ErrorCode.NOT_FOUND`
(`404`), placed before the catch-all.

**Validation:** rerun after the fix: `404`, as expected.

## Failure 3: `ShortUrlRepositoryConcurrencyIntegrationTest` — expected 50, got 0

**AI recommendation (first attempt):** submit 50 `Runnable`s to a fixed `ExecutorService`
via `pool.submit(...)`, without capturing the returned `Future`s.

**Result:** `click_count` was `0` after all 50 tasks supposedly ran, with no error reported
by the test itself.

**Investigation:** recognized that discarding `Future`s from `ExecutorService.submit(...)`
silently swallows any exception thrown inside the task. Rewrote to capture
`List<Future<Integer>>` and call `.get()` on each, which surfaced the real exception:

```
jakarta.persistence.TransactionRequiredException
```

**Root cause:** `ShortUrlRepository.recordClick` is a `@Modifying` query with no
`@Transactional` of its own, by design — it relies on its caller (`ClickEventListener`, in
production, which is itself `@Transactional`) to provide a transaction. Calling it directly
from a test with no surrounding transaction violates that contract.

**Engineer decision:** this is a test-setup gap, not a product bug — the production code
path already always calls `recordClick` from a transactional context. Fixed the test by
wrapping each concurrent call in a `TransactionTemplate`.

**Validation:** rerun after the fix: `click_count == 50`, all 50 `Future.get()` calls
returned `1` (one row updated) with no exception.

## Summary

Of three failures debugged in this pass, two (`1` and `3`) were test-authoring mistakes
corrected before reporting results, and one (`2`) was a genuine, previously-undetected
product bug, fixed at the source. None were resolved by loosening an assertion to match
observed (wrong) behavior.
