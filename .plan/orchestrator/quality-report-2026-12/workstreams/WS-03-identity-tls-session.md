# WS-03: TLS, authentication and session

epic: quality-report-2026-12

> Charter document for one workstream. Tracked in the `workstreams[]` field of the epic header.

## Charter

Inbound and outbound TLS, the authentication stage and the BFF session flow. Closed when the TLS posture survives every reload and a live session refreshes and answers user-info for its whole lifetime.

## Scope

- In scope: tls/, auth/ (stage and trust resolution), bff/, quarkus/BffRuntimeProducer
- Out of scope: token-library behaviour: QR-022, QR-023, QR-040 are owned by api-sheriff-tokensheriff-dedup

## Plans

| Plan | Status | Notes |
|------|--------|-------|
| PLAN-04-tls-and-authentication | staged | TLS termination, trust and authentication stage — 16 findings |
| PLAN-05-bff-session-flow | running | BFF: gateway-owned session findings — 13 findings; 15 moved to api-sheriff-tokensheriff-dedup PLAN-05 |

## Sequencing and Surface Notes

- PLAN-04 and PLAN-05 are disjoint in source apart from `doc/configuration/authentication-and-oidc.adoc`; they may run together.
