# Landing Analysis: PLAN-05 — BFF session flow

epic: quality-report-2026-12
workstream: WS-03
pr: #760 (merged through the merge queue as `3167dab4`, final head `e238ca2e`)

> Landing record for one shipped plan, written by the `analyze` verb on 2026-12-29 after checking the inbox
> message `rb-05-bff-session-flow-001.md` against the merged code, the pull request, CI and Sonar.

## Deliverable Fidelity vs Spec

| Deliverable (spec) | Verdict | Evidence |
|--------------------|---------|----------|
| 1. Sealed session cookie codec (QR-215, QR-244, QR-245) | shipped-as-specified, one statement left stale | `bff/cookie/SealedSessionCookieCodec.java:604,614` (issuer and client id length-prefixed in the associated data, version 3); `bff/cookie/CookieKeyMaterial.java:306,327`; tests `SealedSessionCookieCodecTest.shouldRejectIssuerMismatch`, `CookieKeyMaterialTest.shouldRefuseAPlaceholderKey`. QR-244: ADR-0018:196 keeps the old statement (L2-5) |
| 2. Reserved endpoints (QR-030, QR-049, QR-093, QR-164, QR-166, QR-235) | shipped-modified | QR-030, QR-049, QR-093, QR-166, QR-235 trace to code and tests (`edge/reserved/ReservedPathHandler.java:208`, `bff/login/ScopedEngineFlows.java`, `bff/reserved/CallbackEndpoint.java:436,445`, `config/validation/rule/OidcClientRules.java:423,501`). QR-164 is partly open (L2-1, L2-2). QR-030: the counter is there, the log latch is unchanged, as the lane decided and disclosed (L2-3) |
| 3. Session documentation (QR-063, QR-160, QR-162, QR-163) | shipped-as-specified | `doc/configuration/authentication-and-oidc.adoc`, `doc/user/bff-session.adoc`, `doc/fapi_status.adoc`, `doc/security-threat-model.adoc`; `ReservedPathRegistryTest.shouldReserveNoLogoutPathWhenTheKeyIsOmitted` pins the code |

12 of 13 findings are fixed. **QR-164 is fixed in part**: the remainder is appended to PLAN-08 as deliverable 6.
The message's sentence "Every finding is fixed … Deferred: none" is therefore wrong for QR-164.

## Three-Layer Analysis

Read by one read-only agent: by reading, no build, no test run, no write. The orchestrator re-read L2-1, L2-2,
L2-5, L2-6, L2-7, L2-8 and L3-1 at the file and line given. L2-3, L2-4 and the layer-3 rows marked "confirms" are
recorded from the agent's reading and not re-read.

- **Dispatch:** one read-only leaf — reason: 57 files of session security code, and the landing message was written
  by the session that runs this analysis, so the read had to be unanchored
- **Verdict:** layer 1 findings (1 minor, 1 info); layer 2 findings (6 minor, 2 info); layer 3 findings (1 minor, 3 info)

### Layer 1 — Specified

| Finding | Claim | Verdict | Polarity | Evidence (file:line) |
|---------|-------|---------|----------|----------------------|
| L1-1 | "Done when" asks for a test that fails at `f77c0834` for every HIGH/MEDIUM finding. QR-063 is a documentation finding; no such test can exist. The lane said so | checked | refutes | spec § Done when; `ReservedPathRegistryTest.shouldReserveNoLogoutPathWhenTheKeyIsOmitted` |
| L1-2 | The premises of the code findings hold at the parent `1f97badf`, as the removed lines show | checked | confirms | diff of `3167dab4` |

The hypothesis "each finding still reproduces" is stamped `corroborated` on the spec. **Layer 1 verdict:** findings — 2

### Layer 2 — Implemented

| Deliverable | Code trace | Test that can fail | Unexplained file / unborne claim | Verdict |
|-------------|------------|--------------------|----------------------------------|---------|
| 1 | `SealedSessionCookieCodec.java:614`, `CookieKeyMaterial.java:327`, `BffRuntimeProducer.java:709` | `SealedSessionCookieCodecTest`, `CookieKeyMaterialTest`, `BffRuntimeProducerTest.shouldBindIssuerAndClientIdIntoTheSealedCookie` | L2-5 | checked |
| 2 | `ReservedPathHandler.java:208`, `CallbackEndpoint.java:436,445`, `OidcClientRules.java:423,501` | `GatewayEdgeRouteBffWiringTest.refusedBackchannelLogoutIsMetered`, `ScopedEngineFlowsTest.shouldRefuseAFailedDiscovery`, `CallbackEndpointTest`, `OidcClientRulesTest.LandingTargets` | L2-1, L2-2, L2-3, L2-4 | checked |
| 3 | the four documents above | `ReservedPathRegistryTest` (cannot fail at the base, as the lane says) | L2-6, L2-7, L2-8 | checked |

- L2-1 (minor, false claim): QR-164, stale ordinals. `bff/reserved/UserInfoEndpoint.java:34` still says "a sixth-minus-one reserved gateway path". The diff changes no ordinal.
- L2-2 (minor, false claim): QR-164, cookie-mode carve-out. "server-mode BFF" remains at `edge/reserved/package-info.java:17`, `edge/GatewayEdgeRoute.java:511` and `UserInfoEndpoint.java:38`; `ReservedPathHandler` was corrected.
- L2-3 (minor): QR-030, second half. `bff/logout/LogoutRejectionLog.java:78` still latches the WARN per reason for the life of the process. The lane disclosed this as a decision and still lists QR-030 as fixed.
- L2-4 (minor): QR-093. The tests cover the static `BffRuntimeProducer.engineExchange` (`BffRuntimeProducerTest.java:1959`) and an endpoint fed `ExchangeFailedException`. No test of the assembled runtime would go red if the wrapper at `BffRuntimeProducer.java:763` were removed.
- L2-5 (minor, false claim): QR-244. `doc/adr/0018-…adoc:196` still says a cookie of a withdrawn key "carries a key id the gateway does not hold".
- L2-6 (minor): `doc/development/README.adoc:105` still names `FORMAT_VERSION` 2.
- L2-7 (info): `doc/adr/0073-…adoc:117` lists `UPSTREAM_ERROR` as raised after stage 4; a failed discovery now raises it before.
- L2-8 (info): `BffTlsRelaxationIT.java:228`: the Javadoc of the constant `UPSTREAM_ERROR` still describes the old event.

No file of the diff is unexplained. **Layer 2 verdict:** findings — 8

### Layer 3 — Correct

| Defect | File:line | Triggering input | Effect | Severity |
|--------|-----------|------------------|--------|----------|
| L3-1 | `config/validation/rule/OidcClientRules.java:525`, `RuleSupport.java:154` | `oidc.logout.final_redirect: https://user:s3cret@app.example.com/bye` (or a secret in the query) | The value is refused and echoed into the boot ERROR record. `renderForMessage` escapes and cuts at its length cap but does not redact, so user information in the URL is logged | minor |
| L3-2 | `OidcClientRules.java:584` | a host with `_` or a non-ASCII IDN host in `final_redirect` | `java.net.URI` reads no host; a configuration that booted before is refused. Fails closed | info |
| L3-3 | `OidcClientRules.java:655` | `https://gw.example.com./<logout path>` | Refused as a loop, although `ReservedPathRegistry.match` compares hosts by `equalsIgnoreCase` only, so the request would not reach the endpoint. Over-strict, harmless | info |
| L3-4 | `BffRuntimeProducer.java:1579` | an `IllegalStateException` of a gateway collaborator inside the engine exchange | Answered `400`, logged at DEBUG, not counted as an error; it was a `500`. Disclosed by the lane | info |

Read and found sound: the associated data is unambiguous and a version-2 cookie is refused before any cipher
(`SealedSessionCookieCodec.java:418,614`); `isPlaceholder` refuses a random key with a probability of about 2^-128;
the `iss` check runs after binding and state are proven (`CallbackEndpoint.java:435`); every `400` of the dispatched
back-channel endpoint is counted once (`ReservedPathHandler.java:208`); no bypass of the landing-target rule was
found (dot segments, encoded separators, `//`, user information, numeric hosts, ports above 65535).

**Layer 3 not shown by reading:** whether the identity providers in use send `iss` on every error response when they
announce support (if one does not, a silent widening never re-drives); whether the tests pass.

**Layer 3 verdict:** findings — 4

### Conformance to the Project's Own Rules

| Rule source | Rule | Verdict | Evidence |
|-------------|------|---------|----------|
| CLAUDE.md § Logging | CuiLogger, `%s`, LogRecord documented | conforms | `discovery-failed` in `BffLogMessages` and `doc/LogMessages.adoc` (ApiSheriff-132) |
| CLAUDE.md § Security | never expose sensitive data in logs | deviates | L3-1 |
| CLAUDE.md § Testing, Pre-1.0 | no Mockito or Hamcrest, no `@Deprecated`, no compiler-warning suppression | conforms | diff |
| CLAUDE.md § Testing | a key that acts has a test that goes red | deviates | L2-4 |
| CLAUDE.md § Javadoc | `@since` on public types | conforms | `ExchangeFailedException`, `IssuerCheck` |
| spec | changed behaviour updates the page that states it | deviates | L2-5, L2-6, L2-7 |
| spec | `verify -Ppre-commit`, `verify`, Sonar zero | not_shown_by_reading | see Metrics and Routing below |

## Minors kept here (no deliverable)

| Finding | Severity | File:line |
|---------|----------|-----------|
| L2-3 QR-030 log latch unchanged | minor | `bff/logout/LogoutRejectionLog.java:78` |
| L2-4 QR-093 wiring without a test of the assembled runtime | minor | `quarkus/BffRuntimeProducer.java:763` |
| L3-1 user information of `final_redirect` in the boot error | minor | `config/validation/rule/OidcClientRules.java:525` |
| L3-2 underscore and IDN hosts refused | info | `OidcClientRules.java:584` |
| L3-3 trailing-dot host over-strict | info | `OidcClientRules.java:655` |
| L3-4 collaborator `IllegalStateException` answered `400` | info | `BffRuntimeProducer.java:1579` |
| L1-1 unsatisfiable "Done when" clause for QR-063 | minor | spec |
| L2-8 stale Javadoc of a test constant | info | `BffTlsRelaxationIT.java:228` |
| Lane residue: the reason list of ApiSheriff-132 is hand-maintained | info | `doc/LogMessages.adoc` |
| Lane residue: the engine's `IssValidator` writes an unlatched WARN (token-sheriff) | info | outside this repository |

## Metrics and Anomalies

- Tokens: `unknown` (the harness measured none; the one missing required fact of the message).
- Duration: not recorded.
- Anomalies: one quality-gate run killed by the kernel for lack of memory while other sessions built; two CI
  failures before the merge, both from values the change moved (`BffTlsRelaxationIT`, `ReservedPathRulesTest`); four
  CodeRabbit rounds on the host comparison of `OidcClientRules`. No plain `verify` on the last four heads (the gate
  rewrote blank lines only). The "fails at `f77c0834`" evidence was produced by disabling the fixes at the head.

## Routing and Merge Behavior

- Review: CodeRabbit, 10 threads resolved, 5 body findings. Re-read on 2026-12-29T09:00Z with `review-gate`:
  `unresolved_review_threads` 0 (same), `review_body_findings_total` 5 (same). `review_body_findings_handled` 5 is
  **not re-verified**: the gate holds no dispositions after the run. `e238ca2e` was seen by no full review. Sourcery
  skipped the pull request.
- CI/merge: merge queue, `3167dab4`. The five workflow runs of the merge commit on `main` are green
  (Maven Build with `deploy-snapshot`, Integration Tests, Demo Client E2E, Config Validation, Scorecard).
- Halt-answer provenance: none.
- Sonar: the message says 0. The re-read after the merge answers `undecidable` (`head_revision_unavailable`); the
  analysis it names is of `e238ca2e`, the final head. Recorded as unknown at re-read, not as a difference.
- Collision with PLAN-01 (ran beside it): PLAN-01 merged `main` after this landing (`3f62014b`) with no conflict
  reported in either message. The gate had predicted the shared files.

## Reconciliation Actions

- [x] row `status` → `shipped`
- [x] row `pr` stamped — 760
- [x] row `landing` stamped — `landings/PLAN-05.md`
- [x] row `plan_marshall_plan_id` stamped — `05-bff-session-flow`
- [x] epic.md narrative reconciled (queue annotation, decision, open defect for `total_tokens`)
- [x] PLAN-08 extended by deliverable 6 (QR-164 remainder and the stale statements)
- [x] resume anchor updated
- [x] `queue-view.md` regenerated

## Follow-Ups

Routing under the plan profile `consolidating` (`standards/plan-profiles/consolidating.md`): a false claim becomes
a deliverable and joins the open staged plan of its surface; minors and infos stay in this record.

- QR-164 remainder (L2-1, L2-2) and the statements the lane reported as corrected or left stale in documents
  (L2-5, L2-6, L2-7): appended to PLAN-08 as deliverable 6.
- Everything else: the table above. L3-1 is the one an operator may want fixed sooner; it is reported to the
  operator with this landing.
