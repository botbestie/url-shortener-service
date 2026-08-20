# Evidence: Short-Code Collision Handling

**Evidence basis:** Mixed. The *implementation* (`ShortUrlWriter`, the retry loop in
`UrlService`, the DB `UNIQUE` constraint) predates this documentation pass — that part is
**retrospective traceability**, reconstructed from the code and its comments, not a quoted
session transcript. The *verification* described below — re-reading the implementation
against the log's own claims and confirming it against `UrlServiceTest` — is **directly
evidenced**: it happened in this session while preparing
[`ai-engineering-log.md`](../ai-engineering-log.md).

Exact original prompt unavailable; this record summarizes the contemporaneously documented
interaction (via `ShortUrlWriter`'s own javadoc, which explicitly narrates the reasoning)
and the resulting engineering decision, plus this pass's verification of it.

## Task

Guarantee short-code uniqueness under concurrent creation requests without a distributed
lock.

## Context given to AI (reconstructed)

A random Base62 code generator (`ShortCodeGenerator`) with no inherent uniqueness guarantee,
paired with a `short_code` column that must be unique.

## AI recommendation (reconstructed initial approach)

```java
if (!repository.existsByShortCode(code)) {
    repository.save(candidate);
}
```

## Engineer decision

**Rejected → safer alternative implemented.** A check-then-insert has a TOCTOU
(time-of-check-to-time-of-use) race: two concurrent requests can both observe "available" in
the gap between the read and the write, since no lock is held across that gap. This is
stated directly in `ShortUrlWriter`'s javadoc as the reason for its design.

## Accepted / Modified / Rejected

Rejected → safer alternative implemented (not "accepted with modification" — the original
approach was structurally wrong under concurrency, not merely imperfect).

## Rationale

The database `UNIQUE` constraint (`uq_short_url_short_code`) is the only construct that's
atomic across concurrent transactions. The final approach:

```text
Generate code (SecureRandom, ShortCodeGenerator)
  → INSERT (ShortUrlWriter.insertAttempt, own REQUIRES_NEW transaction)
  → DB UNIQUE constraint is the authority, not a prior existsByShortCode read
  → collision (DataIntegrityViolationException)?
       → yes: bounded retry (app.shortcode.max-generation-attempts, default 5),
              each attempt isolated in its own transaction
       → no: return the persisted row
  → retries exhausted → ShortCodeGenerationException (HTTP 500 — INTERNAL_ERROR, an
    operational anomaly, not a client-caused conflict)
```

- Pre-checking availability is not authoritative — see above.
- DB uniqueness is authoritative because it's enforced atomically by the database itself.
- Retries are bounded, not unbounded — exhaustion is a defined failure mode, handled
  through the application's standard error path rather than retrying indefinitely.
- Each attempt runs in its own `REQUIRES_NEW` transaction specifically because, after a
  constraint violation, JPA marks the *current* transaction rollback-only; retrying inside
  that same transaction would fail with `UnexpectedRollbackException` at commit regardless
  of whether the retry itself would have succeeded. `ShortUrlWriter` also has to be a
  separate Spring bean from `UrlService` for this to work — calling an `@Transactional`
  method via `this.insertAttempt(...)` from within the same class bypasses Spring's proxy.

## Resulting code/files

`ShortUrlWriter.java`, `UrlService.insertWithGeneratedCode`/`insertWithCustomAlias`,
`V1__create_short_url_table.sql` (`uq_short_url_short_code`).

## Validation

Re-verified against the actual current source while writing this file (not assumed from
memory of an earlier description). Confirmed by
`UrlServiceTest.generatedCodeCollisionIsRetriedUntilSuccess` (retries on collision, succeeds
on the third attempt) and `.exhaustingRetryAttemptsThrows` (exhausts all configured attempts
and throws) — both passing as of this pass's full test run (62/62 tests green, see
[`../testing-strategy.md`](../testing-strategy.md)).
