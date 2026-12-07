envelope_version=1
sender_type=plan
sender_id=kidicap-gateway-downstream
epic=api-sheriff-tokensheriff-dedup
kind=finding
created=2026-12-07T09:31:46Z

# Adoption of 0.2.6 — upstream step-up adopted; two findings (ERROR per answered challenge, silent egress refusal), two requests, integration tests for five properties

Filed by the downstream deployment `kidicap-gateway` after raising its parent from API Sheriff 0.2.4 to
0.2.6 (Java changes of 0.2.5 and the image release 0.2.6). Evidence ids (`IT-…`, `M-…`) refer to the
downstream's protocols under `doc/protokolle/`. The epic `kidicap-gateway-requirements` is archived; this
message goes to the running epic.

### Adopted, no action needed

* **`uniform_not_found` (ADR-0073)** — kept at its default and declared explicitly. The downstream's checks
  for bearer 401, CSRF 403, 405, 413 and the route filter's 400 now expect `404` (IT-KORGA-BEARER-09 to -13,
  -17, -18, IT-KORGA-SESSION-10, -15, -16, IT-ROUTING-25, -28, IT-KORGA-APP-17); the floor, the reserved
  paths, scope 403 and the session branch keep their status (IT-ROUTING-19 to -24, IT-AUTH-05,
  IT-KORGA-BEARER-05, IT-KORGA-SESSION-17, IT-KORGA-API-03). Bearer clients are told to renew by `exp`.
* **`auth.upstream_step_up` (PLAN-20, downstream 006/009)** — switched on at the application's API endpoint.
  Observed with fixed challenges from the test upstream: scope outside the grant and `acr_values` → `403`
  with `step_up_url` (IT-KORGA-STEPUP-01, -02, -04, -05); scope the token carries → `403` without, ApiSheriff-155
  (-03, -08); request with a body → `step_up_url`, no replay (-10, -11); bearer branch and a refusal
  without challenge relayed unchanged (-06, -07, -09); the step-up page answers `refused` without
  navigation proof and for a scope Keycloak refuses at the push, the session survives (-12 to -16).
* **Logout navigation proof** — checks send Fetch Metadata; without it, and with a foreign `Origin`, the
  confirmation page comes back and the session survives (IT-LOGOUT-08 to -11).
* **Fair pending-authorization store (#581, downstream 007)**, **unknown-kid JWKS refresh (PLAN-24,
  downstream 011;** after a Keycloak restart with new keys the first token is rejected with `ApiSheriff-136`
  and the next one six seconds later is accepted, M-18 — as ADR-0063 describes), **`cookies` block** (no block: neither `Cookie` nor `Set-Cookie` crosses,
  IT-KORGA-APP-26, -37), **identity-header strip** (IT-KORGA-APP-34, -35).
* **Session limits** — `idle_timeout_seconds: 1800` and `max_sessions_per_subject: 10` declared explicitly.

### Finding: every challenge the gateway answers itself logs an ERROR

With `auth.upstream_step_up: true`, each challenge the gateway answers itself (scope outside the grant,
scope the token carries, `acr_values`; GET and POST alike) leaves one line in the log:

    ERROR [io.vertx.core.http.impl.HttpClientResponseImpl] (vert.x-eventloop-thread-…) Stream reset: 0: io.vertx.core.http.StreamResetException: Stream reset: 0

Four lines for IT-KORGA-STEPUP-01, -03, -04 and -10; reproduced singly with one `acr` challenge (one line)
and a `403` without challenge (none). The answers are correct; the line comes from discarding the
upstream's response. In operation it pages on a non-error. Ask: drain or reset the upstream response
without an ERROR record (DEBUG at most). Downstream evidence: M-01.

### Finding: `oidc.allowed_egress_hosts` is not derived

Unlike the JWKS fetch, the OIDC back-channel derives no exemption from the issuer. On the first run every
login failed with `500` against a Keycloak on a private cluster address, and the gateway's log carried no
line naming the egress refusal (measured again: `IDP_EGRESS_HOST` on a foreign host → login `500`, readiness
`200`, bearer `200`, no line at WARN or above; M-19). The downstream now sets `allowed_egress_hosts: ["${IDP_EGRESS_HOST}"]`
(IT-LOGIN-02). Two asks, either is enough: derive the issuer's host as the JWKS fetch does, or log the
refused egress at `WARN` with the host and the key that would admit it.

### Requests

1. **Replay with a body** (downstream task AU-3). The replay after a scope refresh covers `GET`/`HEAD`
   without a body only. The downstream's backend contract reports `insufficient_scope` before any side
   effect, so a buffered replay of a `POST` within the strict body limit would be safe for it. Acceptance:
   a `POST` whose challenge names a scope in the grant reaches the backend twice, the client sees one
   answer, no authorization request.
2. **Customisable logout confirmation and step-up completion pages** (downstream task AU-19). Both are fixed
   English pages; the portal has a template. The downstream's users are German-speaking. Acceptance: both
   pages come from an operator template (as `portal.template`), or at least take their text from
   configuration.

### Request: integration tests for properties the downstream states but cannot measure

Same form as `kidicap-gateway-downstream-012`. Read at tag 0.2.6: the six tests cited so far (M-47, M-48,
M-49, M-53, M-56, M-61) still assert the same; integration tests now cover M-40, M-42, M-44, M-51, M-52,
M-54, M-55, M-59, M-64, M-66, M-67 and parts of M-41, M-50, M-60, M-62, M-68, M-69 — thank you. What is
left, split off from those parts:

| Downstream id | Property | Covered so far |
|---|---|---|
| M-70 | pending logins are bounded overall (10,000), expired first; a store full of live records answers a new login `503` with `Retry-After` (`ApiSheriff-145`) | per-source cap only (`BffPendingLoginBoundIT`); the rest unit-tested |
| M-71 | with only `oidc_verify_hostname: false`, the key set does not load, tokens are refused and the login fails too | the other direction (`BffTlsRelaxationIT.theKeySetRelaxationAloneDoesNotAdmitTheBackChannel`) |
| M-72 | a refresh against an IdP that is not reachable at all (connection refused, DNS) or answers a `5xx` other than `503` keeps the session | `503` and connection reset (`BffRefreshTransientFailureIT`) |
| M-73 | a request with a body is not replayed after the refresh, even when the challenged scope is in the grant | `GET` replay only (`BffUpstreamStepUpReplayIT`); the body rule is unit-tested |
| M-74 | `enumeration_detection` in `observe` mode logs `ApiSheriff-141` without changing any answer | the log line is asserted in `block` mode only (`EnumerationDetectionIT`) |

`ApiSheriff-134`, which the downstream's M-62 used to name, is retired; M-62 now cites only the `400` and the
missing session (`BffUnboundTokenResponseIT`).

### Observations, no request

* The integration-test image of the downstream was not restarted after a rebuild under a kept stack; that
  was the downstream's own test script and is fixed there. No upstream change.
