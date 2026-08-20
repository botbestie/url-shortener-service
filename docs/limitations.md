# Known Limitations

Explicitly out of scope for this prototype. Each was a deliberate choice to keep a
2–3 day assessment focused and defensible, not an oversight — listed here so nothing is
silently assumed to exist.

- **No external identity provider.** `AuthController`/`JwtIssuer` is a demo-only token
  issuer — anyone can mint a token for any subject/role.

  > The token endpoint exists only to make the assessment runnable without an external
  > identity provider.
  >
  > In production, token issuance would be removed from this service and delegated to an
  > external IdP such as Okta, Ping Identity, Cognito, Auth0, or Microsoft Entra ID.

  See [`risks-and-tradeoffs.md`](risks-and-tradeoffs.md) for the HS256/shared-secret risk
  this implies in the meantime, and [`architecture.md`](architecture.md#authentication) for
  the issuer-validation and weak-secret-detection hardening already in place around it.
- **No multi-region deployment.** Single-region topology; no cross-region replication or
  failover story. Out of scope unless a stated availability/latency SLA required it.
- **No Kafka/event-streaming; analytics events are non-durable.** Click analytics use an
  in-process `@Async` listener on a bounded executor, not a message broker. Spring
  application events used for click analytics are in-process and non-durable: if the
  application terminates after the redirect is issued but before the async listener commits
  the analytics update, that click may not be persisted — there is no queue or log to
  replay it from. `click_count` therefore represents the number of successfully persisted
  click events, not a real-time or absolutely guaranteed count of every redirect ever
  issued (see [`architecture.md`](architecture.md#analytics--precise-async-and-transaction-semantics)
  for the full semantics). The event shape (`ClickRecordedEvent`) is intentionally
  broker-agnostic (`Redirect → Kafka/SQS/Kinesis → analytics consumer → analytics store`)
  so a future swap wouldn't require changing the publishing side — but no broker is
  introduced now, per this assessment's explicit instruction not to add infrastructure the
  current scale doesn't need.
- **No Kubernetes / container orchestration.** Runs as a single Spring Boot application via
  `docker-compose.yml` for local dependencies (Postgres, Redis); no Helm charts, no
  orchestration manifests. A single Spring Boot service doesn't need a microservice
  deployment story.
- **No URL malware/reputation scanning.** `UrlValidationService` checks structural validity
  (scheme, host, userinfo, length, self-reference) only — it does not check the destination
  against any threat-intelligence or reputation source.
- **No geo analytics.** Click tracking is a count + last-accessed timestamp; no IP-based
  geolocation is recorded.
- **No bot detection.** Rate limiting (see [`ambiguous-scenario.md`](ambiguous-scenario.md))
  addresses request *volume*, not request *origin/intent* — no user-agent analysis,
  CAPTCHA, or behavioral fingerprinting.
- **No distributed tracing backend.** `TraceIdFilter` produces a correlation ID in logs and
  error responses (MDC-based), but there is no OpenTelemetry/Zipkin/Jaeger export wiring
  it into a distributed trace across services.
- **No advanced quota management.** Rate limiting is a flat per-minute count; there is no
  per-account plan/tier system, no monthly quota, no billing-linked throttling.
- **No trusted-proxy client-IP resolution.** Anonymous rate-limit identity uses the socket
  peer address (`request.getRemoteAddr()`) and does not trust arbitrary client-supplied
  forwarding headers — see [`architecture.md`](architecture.md#request-flow-authenticated-api)
  and [`ai-evidence/03-rate-limiting.md`](ai-evidence/03-rate-limiting.md) for the bypass
  this closed. Deploying behind a reverse proxy or load balancer would require configuring
  trusted-proxy client-IP resolution at the framework/infrastructure boundary (e.g. Spring's
  `ForwardedHeaderFilter` with an explicit trusted-proxy allowlist); that configuration does
  not exist in this prototype because no such infrastructure is in front of it today.
- **No persistent rate-limit fallback.** If Redis is unavailable, rate limiting fails open
  (see [`risks-and-tradeoffs.md`](risks-and-tradeoffs.md)) rather than falling back to a
  secondary store (e.g. an in-memory local counter per instance).
- **No "list my URLs" endpoint.** Only lookup by known short code exists; `owner_id` is
  indexed in anticipation of this, but the endpoint itself was never requested.
- **No expired-link cleanup job.** Expired links stop redirecting (enforced at read time);
  rows are never purged. The partial index on `expires_at` anticipates a future job, but
  none is scheduled.

None of these are silently missing — each is a scope boundary stated up front, consistent
with the assessment's own instruction not to introduce Kafka, Kubernetes, microservices, or
other infrastructure the current scale doesn't justify.
