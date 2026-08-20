# Greenfield Scenario: URL Shortening + Redirect

This documents the original build of the core shortening/redirect capability as a
greenfield scenario — there was no prior codebase, no existing entity, no existing
endpoint. It was built as a single coherent pass rather than a literal "weak v1, then
upgrade" sequence (shipping known-worse code temporarily has no reader benefit), but the
decomposition below reflects the actual order of engineering decisions that were made.

## 1. Requirement

> Build a URL shortener: given a destination URL, return a short code; given a short code,
> redirect (302) to the destination. Creation is authenticated; redirect is public.

## 2. Clarification

The raw requirement left several things unspecified. Rather than guess silently, each was
turned into an explicit assumption (full table in
[`requirements-and-assumptions.md`](requirements-and-assumptions.md)):

- Is `expiresAt` mandatory? → No, optional.
- What happens on a custom-alias collision? → Hard `409`, no silent substitution.
- 301 or 302? → 302, both because the spec said so and because destinations can change.
- Does `GET details` include click stats? → No — that's `GET analytics`'s job, owner/admin only.

## 3. Task decomposition

The build was broken into independently reviewable, independently testable slices, compiled
after each stage rather than writing everything and debugging at the end:

1. Define the API contract (`CreateUrlRequest`, `UrlResponse`, `UrlDetailsResponse`) —
   what fields exist, what's optional, what's owner-only.
2. Design the entity (`ShortUrl`) and Flyway migration (`V1__create_short_url_table.sql`) —
   including the `UNIQUE` constraint on `short_code` up front, since the concurrency
   strategy depends on it existing at the DB level from day one.
3. Implement the Base62 generator (`ShortCodeGenerator`) — `SecureRandom`, not a
   predictable sequence, so codes are non-sequential and difficult to predict (raising the
   cost of scraping/enumeration, not eliminating it — see
   [`ai-engineering-log.md`](ai-engineering-log.md#base62-short-code-predictability--precise-wording)
   for the precise framing; short codes are identifiers, not authentication secrets).
4. Implement persistence with collision handling (`ShortUrlWriter`, bounded retry loop in
   `UrlService`) — the TOCTOU race and the `REQUIRES_NEW` transaction-isolation
   requirement were identified at this stage (see
   [`architecture.md`](architecture.md#short-code-generation-and-collision-handling)).
5. Implement the redirect path (`RedirectController`, `UrlService.resolveForRedirect`) —
   initially just Postgres, before caching was layered in (see
   [`brownfield-scenario.md`](brownfield-scenario.md) for that specific addition).
6. Implement URL validation as its own component (`UrlValidationService`) — isolated from
   `UrlService` so it's exhaustively unit-testable without touching the database.
7. Wire up global error handling (`GlobalExceptionHandler`, `ErrorCode`, `ErrorResponse`) —
   built early enough that every subsequent feature could just throw a domain exception and
   get a consistent response shape for free.
8. Unit tests (`ShortCodeGeneratorTest`, `UrlValidationServiceTest`, `UrlServiceTest`) —
   Mockito, no Spring context, fast feedback on business logic.
9. Integration tests (`UrlLifecycleIntegrationTest`) — Testcontainers Postgres, real JWT,
   full create → redirect → analytics → delete → post-delete-404 lifecycle through MockMvc.

## 4. Implementation

All production code for this slice (entity, repository, services, controllers, exception
hierarchy) was generated incrementally by Claude inside Claude Code, working directly in
this repository with a real compiler and real test runner — not generated once from a
prompt and left unverified.

## 5. AI assistance vs. engineer-owned decisions

| Decision | Owner |
|---|---|
| Which fields belong on `CreateUrlRequest`, what's optional | AI-proposed, engineer-accepted (matches the spec's example payload) |
| DB-level `UNIQUE` constraint as the actual uniqueness guarantee, not `existsByShortCode` | AI-proposed after identifying the TOCTOU race; engineer-accepted as the only correct option |
| `REQUIRES_NEW` per-attempt transaction isolation | AI-proposed; a genuinely non-obvious Spring AOP detail (self-invocation bypasses the proxy), verified by getting the retry test to actually pass rather than trusting it "looked right" |
| 302 vs 301 | Spec-mandated, not a judgment call |
| Whether to expose click stats on the details endpoint | Engineer decision, informed by re-reading the spec's stated access-level split |
| Package structure (feature-oriented, not layered) | Engineer preference, stated up front as a constraint before code generation started |

## 6. Tests

- `ShortCodeGeneratorTest` — length, charset, distinctness across 1000 samples.
- `UrlValidationServiceTest` — scheme/host/userinfo/length rejection matrix.
- `UrlServiceTest` — creation happy path (generated code and custom alias), collision
  retry and retry exhaustion, redirect cache-hit/miss/fallback, expired/inactive handling,
  owner/non-owner/admin authorization for deactivate and analytics.
- `UrlLifecycleIntegrationTest` — full lifecycle against real Postgres + Redis containers
  with a genuinely signed JWT, through the real security filter chain.

## 7. Validation

`./gradlew test` run against real Testcontainers Postgres/Redis, not H2 — see
[`testing-strategy.md`](testing-strategy.md) for the full tier breakdown and current test
counts.

## 8. Result

Six endpoints, a single-table schema with a DB-enforced uniqueness guarantee, a
cache-aside redirect path, and a consistent error contract — all exercised end-to-end by
an automated suite before being considered done. See
[`final-engineering-summary.md`](final-engineering-summary.md) for the full picture
including the brownfield and ambiguous-requirement work layered on top of this base.
