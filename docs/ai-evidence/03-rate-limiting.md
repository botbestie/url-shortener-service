# Evidence: Rate Limiting — Client-IP Trust Review

**Evidence basis:** Directly evidenced — found, fixed, and tested inside the current
session.

## Task

Review how anonymous rate limiting determines client identity, per the explicit instruction
to check whether the code trusts `X-Forwarded-For`/`Forwarded` blindly.

## Context given to AI

"Inspect how anonymous rate limiting determines client identity... If the application
trusts arbitrary client-supplied `X-Forwarded-For`, flag this as a security issue."

## AI recommendation

Read `RateLimitFilter.clientIp()`:

```java
private String clientIp(HttpServletRequest request) {
    String forwardedFor = request.getHeader("X-Forwarded-For");
    if (forwardedFor != null && !forwardedFor.isBlank()) {
        return forwardedFor.split(",")[0].trim();
    }
    return request.getRemoteAddr();
}
```

This unconditionally trusted a client-supplied header. Cross-checked against
`docker-compose.yml`: the application is exposed directly, with no reverse proxy or load
balancer in front of it in this prototype's deployment topology. Nothing in the actual
request path strips or overwrites an inbound `X-Forwarded-For` header before it reaches this
filter. Conclusion: **any anonymous caller can set an arbitrary `X-Forwarded-For` value and
have it used as their rate-limit key**, meaning they can trivially bypass the 30-req/min
anonymous limit by sending a different claimed value on every request.

## Engineer decision

Confirmed as a real, exploitable rate-limit bypass — not a hypothetical or a
defense-in-depth nicety. Fixed by removing the header read entirely; `clientIp()` now
returns `request.getRemoteAddr()` unconditionally, which is the actual TCP peer address and
cannot be spoofed by the client itself.

## Accepted / Modified / Rejected

Accepted (the finding) → fixed (the code).

## Rationale

Chose the "prototype" option from the two presented alternatives (plain `remoteAddr()` vs.
a proxy-aware implementation with a trusted-proxy allowlist) because this service is not
currently deployed behind any reverse proxy — building trusted-proxy configuration for
infrastructure that doesn't exist yet would be speculative, not defensive. The code and its
new javadoc explicitly state what would need to change (Spring's `ForwardedHeaderFilter`
with an explicit trusted-proxy allowlist) if that topology changes later.

## Resulting code/files

`RateLimitFilter.java` (`clientIp()` simplified, javadoc added explaining why);
`RateLimitFilterTest.java` (`anonymousRequestPrefersXForwardedForOverRemoteAddr` — which
asserted the *old*, vulnerable behavior — replaced with
`anonymousRequestIgnoresClientSuppliedXForwardedForHeader`, which asserts a spoofed header
is now ignored).

## Validation

`./gradlew test --tests "com.example.shortener.ratelimit.RateLimitFilterTest"` run directly
after the change: `BUILD SUCCESSFUL`. Full suite rerun afterward
(`./gradlew clean test`): 62 tests, 0 failures — confirmed the change didn't affect any
other rate-limiting or security test.
