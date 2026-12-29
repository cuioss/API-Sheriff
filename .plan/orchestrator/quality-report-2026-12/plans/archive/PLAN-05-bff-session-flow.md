# PLAN-05: BFF: gateway-owned session findings

epic: quality-report-2026-12
workstream: WS-03

> Staged plan spec — one shippable unit of work, implemented through `/land-spec` (runbook lane).
> This spec is SELF-SUFFICIENT: the emitted command is a one-line pointer and carries no brief.
> The full text, proof and recommendation of every finding named below is in
> `.plan/orchestrator/quality-report-2026-12/archive/quality-report/findings.adoc` under the heading `=== QR-NNN` (the review reports, archived in this epic).
> See `persona-plan-orchestrator/standards/orchestration-model.md` for the tier and hand-off contract.

## Objective

Fix the session-flow findings in code the gateway keeps after it moves onto Token Sheriff 0.9.11: the sealed session cookie codec, the reserved endpoints' status codes and metrics, the landing-URL validation, and the session pages of the documentation. The findings in code that Token Sheriff 0.9.11 replaces (refresh coordinator, user-info claim seam, pending-login store, RP-initiated logout helpers, session audit records) are NOT here: they are the acceptance checks of the session-module adoption plan, PLAN-05 of the epic `api-sheriff-tokensheriff-dedup`.

Findings carried: 13 (3 MEDIUM, 6 LOW, 4 INFO). This is a deliberately large plan (plan profile `consolidating`, operator decision 2026-12-25): many findings of one code area are fixed in one pull request.

## Deliverables

1. **Sealed session cookie codec.** Fix every finding listed here, highest severity first; each fix carries the regression test named in the Standing Constraints.
   - QR-215 (INFO) — The sealed session cookie's associated data binds the cookie name, format version and key id, but not the issuer, client or deployment — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/cookie/SealedSessionCookieCodec.java (associatedData)
   - QR-244 (INFO) — The sealed-cookie key id is one byte, so a cookie under a withdrawn key is not always refused as 'a key id the gateway does not hold' — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/cookie/CookieKeyMaterial.java:194
   - QR-245 (INFO) — A provided sealing key is validated for length only, so a placeholder key (all-zero or a repeated byte) is accepted — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/cookie/CookieKeyMaterial.java (decodeKey)
   - Skills: pm-dev-java:java-core, pm-dev-java:java-quarkus, pm-dev-java:java-security
   - Persona: security-expert
2. **Reserved endpoints: status codes, error metric, landing-URL validation.** Fix every finding listed here, highest severity first; each fix carries the regression test named in the Standing Constraints.
   - QR-030 (MEDIUM) — A refused back-channel logout is never counted on sheriff_errors_total under LOGOUT_TOKEN_INVALID although the status table documents it, and the per-reason WARN latch lets one request silence a rejection warning for the life of the process — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/events/EventType.java:285; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/reserved/BackchannelLogoutEndpoint.java:115-137; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/logout/LogoutRejectionLog.java:78-85; doc/architecture/obser
   - QR-049 (MEDIUM) — A provider-discovery failure escapes the documented 502 contract of login, widening and step-up: the discovery resolve is evaluated outside the push's TransportException translation, so it propagates as a raw runtime error rendered 404/500 — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/quarkus/BffRuntimeProducer.java:664,732,745,850; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/login/ScopedEngineFlows.java:299-313; doc/user/tls-scenarios.adoc:983
   - QR-093 (LOW) — A token response missing the ID token (or metadata missing the token endpoint) ends the callback in 500 instead of the documented 400, because the exchange throws a plain IllegalStateException the callback does not catch — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/reserved/CallbackEndpoint.java:430-436; token-sheriff AuthorizationCodeFlow.exchange (lines 323,343)
   - QR-164 (LOW) — Javadoc drift in the reserved-path and CSRF classes (cookie-mode carve-out, who trusts the gateway origin, stale reserved-path ordinals, duplicated-parameter wording) — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/reserved/ReservedPathHandler.java; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/csrf/CsrfDefence.java:76-78; doc/fapi_status.adoc
   - QR-166 (LOW) — The two configured landing URLs are not validated against the values that break them: default_return_url may equal a reserved path (endless redirect), and logout.final_redirect is an unvalidated string — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/OidcClientRules.java:379-405; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/reserved/LoginInitiationEndpoint.java:135-143; api-sheriff/src/main/resources/schema/gateway.schema.json:587
   - QR-235 (INFO) — iss is not checked on an OIDC error response before it steers the callback flow — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/reserved/CallbackEndpoint.java:424-428
   - Skills: pm-dev-java:java-core, pm-dev-java:java-quarkus, pm-dev-java:java-security
   - Persona: implementer
3. **Session documentation.** Fix every finding listed here, highest severity first; each fix carries the regression test named in the Standing Constraints.
   - QR-063 (MEDIUM) — The configuration reference documents oidc.logout.path with a default of /logout, but there is no default; without the key the gateway serves no logout endpoint — at doc/configuration/authentication-and-oidc.adoc:719-720; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/reserved/ReservedPathRegistry.java:242; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/quarkus/BffRuntimeProducer.java (reservedLogoutPath)
   - QR-160 (LOW) — The FAPI status page says the login-binding cookie carries no CSRF weight, which contradicts the threat model (BFF-02) and the gateway's own both-checks code — at doc/fapi_status.adoc:204-211; doc/security-threat-model.adoc:2993-3005; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/reserved/CallbackEndpoint.java:416-420
   - QR-162 (LOW) — The operator guide says an http end-session endpoint is usable; the code accepts an absolute https URI only — at doc/user/bff-session.adoc:1047-1048; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/logout/RpInitiatedLogout.java:228,313-319
   - QR-163 (LOW) — The threat model implies that a link in content under the gateway's own origin cannot end a session; a same-origin top-level link can, because it is a trusted document navigation — at doc/security-threat-model.adoc:3463-3468; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/csrf/CsrfDefence.java (provesTrustedDocumentNavigation)
   - Skills: pm-documents:ref-asciidoc, pm-documents:ref-documentation
   - Persona: documenter

**Done when:**

- For every HIGH and MEDIUM finding listed, a regression test fails at `f77c0834` and passes at the head; it has a positive and a negative case.
- For every LOW and INFO finding listed, the named behaviour or statement is corrected, with a test where the finding is about behaviour.
- A finding that does not reproduce at the head is reported in the landing message with the file and line that shows it, and is not silently dropped.
- `verify -Ppre-commit` and `verify` are green through the executor, and the tree carries no unattributed gate churn.
- The pull request's open Sonar read at the head lists zero new-code issues and zero hotspots left to review, with the rules left open named. A failed read is recorded as `unknown`, never as `0`.
- The landing message lists every finding id of this spec with one of: fixed (commit), not reproducible (evidence), deferred (reason and owner).

## Standing Constraints

- Pre-1.0 rules of `CLAUDE.md` apply: no deprecation, no backward compatibility, remove instead of keeping.
- Fail closed: where a fix must choose between refusing at boot or request time and continuing in a wider posture, it refuses.
- No new dependency and no dependency version change without the operator's explicit approval.
- Build through the executor only (`plan-marshall:build-maven:maven run`).
- Tests: JUnit 5, AAA, CUI generators (`@GeneratorsSource` preferred), no Mockito, PowerMock or Hamcrest; every behavioural fix has a positive and a negative test.
- New INFO/WARN/ERROR log lines use `LogRecord` and are documented in `doc/LogMessages.adoc`; no secret or token value is logged.
- A change of behaviour updates the page that states it in the same pull request, including the matching entry of `doc/security-threat-model.adoc`.
- The pull request stays under 150 changed files. If the work would exceed that, finish the highest severities, stop, and report the remaining finding ids as deferred in the landing message.
- Sonar: an open finding is fixed in a pushed commit, or dismissed only on the operator's selection, recorded as `operator-selected: {issue-key}: {reason}` and transmitted through `plan-marshall:workflow-integration-sonar:sonar_rest transition`. An `undecidable` read blocks the merge.

## Claim Labels

- OBSERVED: all 13 findings listed under Deliverables carry a verification verdict (confirmed, corrected, known or unsettled, flagged per item where not confirmed) recorded at `1547a67d` — read at `.plan/orchestrator/quality-report-2026-12/archive/quality-report/findings.adoc` § `QR-NNN` and `.plan/orchestrator/quality-report-2026-12/archive/quality-report/method-and-coverage.adoc`
- OBSERVED: `f77c0834` differs from `1547a67d` only by the eight report files, which have since been moved into this epic's `archive/quality-report/` — read at `git diff --stat 1547a67d f77c0834`
- HYPOTHESIS: each finding still reproduces at the head the plan starts from — confirm/refute at the first file and symbol each finding names in its Deliverables line (verify-at-outline)
  - verdict: corroborated | checked_at: 1f97badf | by: quality-report-2026-12/analyze | rescoped: n/a | evidence: all 13 findings reproduced at the base: the lane read each at file and line (landing message, Hypotheses), and the removed lines of 3167dab4 show the code premises
- HYPOTHESIS: the recommendation recorded for each finding is the right fix — confirm/refute at `.plan/orchestrator/quality-report-2026-12/archive/quality-report/findings.adoc` § `QR-NNN` Recommendation against the implementing source (verify-at-outline)

## Expected Surface

- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/cookie/CookieKeyMaterial.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/cookie/SealedSessionCookieCodec.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/csrf/CsrfDefence.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/login/ScopedEngineFlows.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/logout/LogoutRejectionLog.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/logout/RpInitiatedLogout.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/reserved/BackchannelLogoutEndpoint.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/reserved/CallbackEndpoint.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/reserved/LoginInitiationEndpoint.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/reserved/ReservedPathRegistry.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/OidcClientRules.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/reserved/ReservedPathHandler.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/events/EventType.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/quarkus/BffRuntimeProducer.java`
- OBSERVED: `api-sheriff/src/main/resources/schema/gateway.schema.json`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/bff/cookie/CookieKeyMaterialTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/bff/cookie/SealedSessionCookieCodecTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/bff/csrf/CsrfDefenceTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/bff/login/ScopedEngineFlowsTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/bff/logout/LogoutRejectionLogTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/bff/logout/RpInitiatedLogoutTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/bff/reserved/BackchannelLogoutEndpointTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/bff/reserved/CallbackEndpointTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/bff/reserved/LoginInitiationEndpointTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/bff/reserved/ReservedPathRegistryTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/config/validation/rule/OidcClientRulesTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/edge/reserved/`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/events/EventTypeTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/quarkus/BffRuntimeProducerTest.java`
- OBSERVED: `doc/architecture/observability-and-errors.adoc`
- OBSERVED: `doc/configuration/authentication-and-oidc.adoc`
- OBSERVED: `doc/fapi_status.adoc`
- OBSERVED: `doc/security-threat-model.adoc`
- OBSERVED: `doc/user/bff-session.adoc`
- OBSERVED: `doc/user/tls-scenarios.adoc`
- HYPOTHESIS: `doc/LogMessages.adoc` [append]

## Dependencies and Sequencing

- Depends on: PLAN-10
- Overlaps with: other plans of this epic on `doc/security-threat-model.adoc` and `doc/LogMessages.adoc` (appends), and where named in the workstream charter.
- Adjacent to: QR-022, QR-023 and QR-040 (token validation) and the fifteen session findings in code Token Sheriff 0.9.11 replaces are owned by the epic `api-sheriff-tokensheriff-dedup` (PLAN-05 there), not by this epic.

## Hand-Off Command

```text
/land-spec .plan/orchestrator/quality-report-2026-12/plans/PLAN-05-bff-session-flow.md
```

Append `effort=<level>` to name the effort. The queue row's lane is `runbook`.

## Write-Boundary

The plan implementing this spec touches only its own repository source and tests. It creates and edits
NO file under `.plan/orchestrator/` other than its own `inbox/{sender}-{seq}` message. The orchestrator
owns every other ledger write. The plan reports its outcome through its PR and its inbox message. See
`persona-plan-orchestrator/standards/orchestration-model.md` § Ledger Write-Boundary.
