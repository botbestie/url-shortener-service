# Evidence: Requirement Analysis / Gap Analysis

**Evidence basis:** Directly evidenced — this task happened inside the current Claude Code
session, before any code or documentation in this pass was changed.

## Task

Inspect the existing, already-implemented URL shortener and produce a gap analysis before
making any changes — what's satisfied, what's partial, what's missing, what's questionable,
and any bugs, security concerns, or test gaps.

## Context given to AI

The engineer described the project as an already-complete interview assessment
("production-style capabilities... already implemented") and explicitly instructed: analyze
first, do not rewrite, identify actual gaps rather than proposing new features, and do not
introduce Kafka/Kubernetes/microservices.

## AI recommendation

Read every production source file, every existing test, the Flyway migration, Docker
Compose config, and the pre-existing README before forming any opinion. Findings reported:

- `RateLimitFilter` (the servlet filter itself — header setting, 429 body, IP/JWT-subject
  keying) had zero dedicated tests, despite `RateLimitService` being well tested.
- No test proved the analytics-authorization matrix (owner-allowed, ADMIN-allowed,
  no-JWT-401) beyond the owner-denied case.
- No test proved `SecurityConfig`'s actuator lockdown or `anyRequest().denyAll()` claims.
- No test proved the atomic-click-update claim under real concurrency.
- No `docs/` directory existed — all narrative content lived in one README.
- No correctness bugs or races were found on initial inspection (later revised — see
  [`05-test-debugging.md`](05-test-debugging.md) for the bug that inspection alone missed
  and only testing caught).

## Engineer decision

Accepted the gap list as the basis for subsequent work, in the stated priority order (tests
before documentation).

## Accepted / Modified / Rejected

Accepted as-is — the gap analysis was descriptive, not prescriptive, so there was nothing to
modify or reject at this stage.

## Rationale

Matches the explicit instruction to inspect before changing anything, and to prefer
"documentation, validation, tests, and small focused improvements over adding unnecessary
features."

## Resulting code/files

None directly — this was a research/analysis task. It shaped the task list that produced
every other file in this `docs/ai-evidence/` directory and the tests referenced throughout
[`ai-engineering-log.md`](../ai-engineering-log.md).

## Validation

The gap list was cross-checked by actually grepping the test tree for coverage before
claiming a gap existed (e.g. confirming no file named `RateLimitFilterTest` existed, rather
than assuming from the class name alone).
