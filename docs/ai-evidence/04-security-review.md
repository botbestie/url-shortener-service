# Evidence: Security Review

**Evidence basis:** Directly evidenced — every item below was checked against the actual
source in this session, and every fix listed was applied and test-verified in this session.

## Task

Review JWT configuration, actuator exposure, deny-by-default routing, and client-identity
trust; fix real findings with the smallest defensible change; document what was verified
but intentionally not changed.

## Context given to AI

A checklist: HS256 on both signing/verification, weak/default secret rejection, issuer
validation, expiration validation, roles-claim mapping, deny-by-default proof, actuator
lockdown proof, and the demo-token-endpoint disclosure requirement.

## Findings and decisions

| Item | Finding | Decision |
|---|---|---|
| HS256 explicit on both sides | Already true — `JwtIssuer` uses `Jwts.SIG.HS256` with a `SecretKeySpec`; `JwtDecoderConfig` uses `NimbusJwtDecoder...macAlgorithm(MacAlgorithm.HS256)` | No change needed |
| Expiration validated | Already true — `NimbusJwtDecoder.withSecretKey(...).build()` wires up `JwtTimestampValidator` by default | No change needed |
| Roles-claim mapping | Already correct — `JwtAuthConverter` maps the `roles` claim to `ROLE_*` authorities | No change needed |
| Issuer validated on decode | **Gap found**: the secret-key builder path does not validate `iss` by default (unlike the `issuer-uri` autoconfiguration path, which does) | Fixed: added `JwtIssuerValidator` alongside the default `JwtTimestampValidator` in `JwtDecoderConfig` |
| Weak/default secret rejection | **Gap found**: no runtime check existed; a deployment could run with the documented-but-unenforced local-dev placeholder secret | Fixed: startup guard fails fast if the secret is under 32 bytes (HS256 minimum); a loud warning (not a hard failure, to preserve the runnable-out-of-the-box demo flow) if the secret still equals the shipped placeholder |
| Deny-by-default routing | Claimed by `SecurityConfig` (`anyRequest().denyAll()`) but unproven by any existing test | Fixed the test gap: added `SecurityLockdownIntegrationTest.unlistedRouteAndMethodCombinationIsDeniedNotJustUnauthenticated` (`PUT /api/v1/urls/{shortCode}` → `403`, not merely `401`) |
| Actuator lockdown | Claimed (`/actuator/health` public, everything else `ROLE_ADMIN`, only `health` exposed) but unproven | Fixed the test gap: `SecurityLockdownIntegrationTest` proves public health, 401-if-unauthenticated, 403-if-non-admin, and 404-if-admin-but-unexposed for `/actuator/env` |
| Demo token endpoint disclosure | Present in code comments and README, but not verbatim in the exact form the assessment specifies | Added the exact required statements to `README.md`'s Security Decisions section and `docs/limitations.md` |
| JWT secret committed to Git | Not applicable — this directory is not a Git repository yet; `.gitignore` already excludes `.env` and `application-secrets.yml`; `.env.example` contains no JWT secret | Documented as verified, no change needed |

## Bug found during this review (not on the original checklist)

While validating the actuator-lockdown test, an admin request to `/actuator/env` (not
exposed per `management.endpoints.web.exposure.include: health`) returned `500`, not the
expected `404`. Root cause, confirmed via the actual stack trace:
`NoResourceFoundException` (Spring's static-resource fallback for any request that clears
security but matches no controller/actuator mapping) was falling through
`GlobalExceptionHandler`'s catch-all `@ExceptionHandler(Exception.class)`. This affects any
structurally-unmapped path reachable past security, not just actuator endpoints. Fixed with
a dedicated `@ExceptionHandler(NoResourceFoundException.class)` mapping to a new
`ErrorCode.NOT_FOUND` (`404`). See [`05-test-debugging.md`](05-test-debugging.md) for the
full diagnosis narrative.

## Accepted / Modified / Rejected

All findings above: accepted and fixed, except "JWT secret committed to Git" (not
applicable) and the three already-correct items (no change needed).

## Resulting code/files

`JwtDecoderConfig.java`, `ErrorCode.java`, `GlobalExceptionHandler.java`,
`SecurityLockdownIntegrationTest.java`, `README.md`, `docs/limitations.md`,
`docs/architecture.md`.

## Validation

`./gradlew clean test`: 62 tests, 0 failures, including every test listed above, run after
all fixes were applied together (not individually claimed without a final combined run).
