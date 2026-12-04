envelope_version=1
sender_type=orchestrator
sender_id=kidicap-gateway-requirements
epic=api-sheriff-0-3-0
kind=finding
created=2026-12-04T08:45:15Z
revision=1
amended=2026-12-04T10:24:34Z

## Transfer 2 of 3: unverified leads, security and verification items from kidicap-gateway-requirements (closing)

### Owed verification

- Maven Build push runs on `main` for `93a4fc6a` (#684) and `13ab3cbb` (#683), including `deploy-snapshot`: not readable through the CI abstraction, unread. The PR-attached benchmark runs of both are green.
- Critical Dependabot alert on `main` (`security/dependabot/6`), reported by the PLAN-36 landing, not verified. Dependabot #679 (`cross-spawn` in `/demo-client`) merged 2026-12-04 as `70724525`, merged by the operator; whether it clears the alert is not verified.
- Maven Build push run on `main` for `860ac1e4` (#685, the S4449 suppression), including `deploy-snapshot`: unread. Its merge-queue run 47312102570 succeeded.
- No dedicated security review ran over PLAN-36. It merged with `finalize-step-simplify` waived at `67f6c399` and functional and code review not re-run after `3cde6ae2` (operator rulings). The PLAN-20 merge (`52e895a1`) also merged on waived re-fires; the orchestrator's three-layer reads are not a security review.

### Leads, not shown by reading (each needs a run)

- Access log on a non-default context path: proven by test for `/` only (`observability-and-errors.adoc` :436-439, `AccessLogRedactionTest` :84-91). A build on another path may write no line, and the boot parity check would still pass.
- Whether a late HTTP/2 body byte arriving DURING the refresh stops the replay from being dispatched with the new token.
- Whether control characters in a request path can reach the access-log line, which passes through no gateway escaper (CWE-117).
- The numeric bound on a request that joins another request's in-flight token refresh (engine defaults not read).
- `EdgeAdmissionTest.admissionRacingTheDrainIsNeverAdmittedAfterTheDrainReturned` failed its own sampling control once on Java 27 and dequeued #684.
- `GatewayEdgeFramingCorpusTest` flake: already tracked in this epic's watch "EDGE / HTTP/2 / IT FLAKE FAMILY"; no new sighting.

### Accepted limits with a reopen trigger (no work owed)

- A hostile `iss` on back-channel logout is logged raw by the token library (WARN `TokenSheriff-114`); reopens if the library gets a sanitizing option (threat model).
- Login initiation has no rate limiter: `rate_limit` is parsed, not implemented, reserved by ADR-0077; a refused login has already cost the identity provider one PAR push. Reopens if a plan or the downstream asks for rate limiting.
- A widening does not revoke the superseded refresh token; reopens only with an identity provider whose revocation is safe.
- PLAN-20's documented step-up limits (binding slots, overlapping step-ups in server mode, bare `403` on displacement): ADR-0086 and `doc/user/bff-session.adoc`.
