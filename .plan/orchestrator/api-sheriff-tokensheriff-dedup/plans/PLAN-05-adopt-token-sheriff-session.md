# PLAN-05: Move the BFF session layer onto Token Sheriff 0.9.11

epic: api-sheriff-tokensheriff-dedup
workstream: WS-02

> Staged plan spec — one shippable unit of work, implemented through `/land-spec` (runbook lane).
> This spec is SELF-SUFFICIENT: the emitted command is a one-line pointer and carries no brief.
> PARKED until Token Sheriff 0.9.11 is on Maven Central and PLAN-03 of this epic has pinned it.
> The full text, proof and recommendation of every `QR-NNN` finding named below is in `.plan/orchestrator/quality-report-2026-12/archive/quality-report/findings.adoc`.
> See `persona-plan-orchestrator/standards/orchestration-model.md` for the tier and hand-off contract.

## Objective

Move the gateway's browser-session layer onto the session module and client seams Token Sheriff ships in 0.9.11 (its epic `client-framework-aspects`, Parts A and B), and delete the gateway copies: the session store and record, the refresh coordinator, the user-info claim seam, the pending-login store and the logout state handling. The sealed-cookie mode stays in the gateway behind the library's binding seam. Fifteen findings of the 2026-12 quality review sit in exactly this code; they are not fixed in the gateway copies but are this plan's acceptance checks: after the move each must no longer reproduce, or it is reported to Token Sheriff.

Findings carried: 15 (2 HIGH, 2 MEDIUM, 10 LOW, 1 INFO), moved here from the epic `quality-report-2026-12` (its PLAN-05) on the operator's decision of 2026-12-25.

## Deliverables

1. **Session core onto `token-sheriff-session`.** Replace the gateway's `bff/session/` store, record and server binding with the library's session module (`SessionBinding`, `ServerSessionBinding`, `SessionRecord`, `SessionConfiguration`). The sealed-cookie mode stays in the gateway behind the library's binding seam (`SessionCookieBinding`); state in the operator documentation that a sealed-cookie binding cannot see that a session ended, so a logout does not win over a request in flight. Wire the library's session events (login, replace, refresh, logout, end) to the audit records `ApiSheriff-10`, `-11` and `-14`, which are declared today and never emitted.
   Acceptance checks:
   - QR-062 (MEDIUM) — The documented audit log records for session creation, session destruction and completed RP logout (ApiSheriff-10/-11/-14) are declared but never emitted by any production code — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/BffLogMessages.java:57,68,98; doc/LogMessages.adoc:42-46
   - Skills: pm-dev-java:java-core, pm-dev-java:java-cdi, pm-dev-java:java-quarkus, pm-dev-java:java-security
   - Persona: implementer
2. **Refresh onto the library's coordinator and disposition table.** Replace `bff/refresh/TokenRefreshCoordinator` (and what of `EndedRefreshTokens` the library covers) with `SessionRefreshCoordinator` and the `CLIENT-38` disposition table. Decide and record the one named difference first: the library keeps the session and revokes nothing when a redemption did not burn the presented token, where ADR-0046 ends it and revokes. Each finding below is an acceptance check against the adopted path: it must not reproduce, or it is reported to Token Sheriff as a finding.
   Acceptance checks:
   - QR-016 (HIGH) — A session whose access token expired more than ~60 s ago can never refresh: the near-expiry check fully validates the stored access token to read exp, the validator throws, and the session route fails until the session times out — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/quarkus/BffRuntimeProducer.java:785-786; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/refresh/TokenRefreshCoordinator.java:425,1050-1052,932; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/GatewayEdgeRoute.java:820-822; api-she
   - QR-082 (LOW) — The ended-refresh-token marker is consulted only inside redeem(); a request whose access token is not near expiry returns CURRENT and is relayed without the marker check, so a retained ended cookie still works until its token nears expiry — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/refresh/TokenRefreshCoordinator.java:425,613; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/cookie/CookieSessionBinding.java:47-49; doc/variants/03-bff-cookie.adoc:183-188; doc/adr/0046-*.adoc:259
   - QR-102 (LOW) — A refused refresh result destroys the session unconditionally and sends clearing cookies even when a concurrent login or widening has already replaced it, unlike the other refusals which use destroyIfCurrent — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/refresh/TokenRefreshCoordinator.java:646,697-703,956-960; doc/adr/0046-*.adoc:338,201; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/refresh/package-info.java:44-49
   - QR-243 (INFO) — With refresh enabled, a session whose IdP granted no refresh token relays its stored access token after expiry, because refresh() returns CURRENT on a null refresh token before the expiry is ever read — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/refresh/TokenRefreshCoordinator.java:425; doc/configuration/authentication-and-oidc.adoc:951-953
   - QR-042 (LOW) — The threat model's absolute statement that one instance never presents the same refresh token twice is contradicted by the behaviour and by the gateway's own user doc, which already documents the single-instance case as an accepted trade-off — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/refresh/TokenRefreshCoordinator.java:495-522,613; doc/security-threat-model.adoc:3286-3288; doc/variants/03-bff-cookie.adoc:176-181
   - QR-121 (LOW) — Four refresh-coordinator concurrency tests use Thread.sleep(100) to get followers into the single flight — at api-sheriff/src/test/java/de/cuioss/sheriff/gateway/bff/refresh/TokenRefreshCoordinatorTest.java:2317,2486,2758,3152
   - QR-192 (LOW) — Several Javadoc passages describe an earlier design of step-up, refresh and the activity cookie — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/refresh/package-info.java:51-59; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/quarkus/BffRuntimeProducer.java:276-278
   - Skills: pm-dev-java:java-core, pm-dev-java:java-security, pm-dev-java:junit-core
   - Persona: implementer
3. **User-info and portal claims onto the library's session-info view.** Replace the internals of `bff/reserved/UserInfoEndpoint`, `ClaimAllowlistFilter` and the claim seam in `quarkus/BffRuntimeProducer` with the library's session-info view (`SessionInfoView`, `SessionInfoClaimSource`, `SessionInfoClaimFilter`); the gateway keeps its reserved-path registration and renders the library's outcome in its own pipeline; the `oidc.user_info.*` keys map onto the library configuration. A live session whose ID token has expired answers user-info and the portal without a 500.
   Acceptance checks:
   - QR-014 (HIGH) — User-info and the signed-in portal answer 500 once the session's stored ID token has expired, although the session is still live, because the claim seam re-validates the stored ID token (expiry included) on every read — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/quarkus/BffRuntimeProducer.java:581-583; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/reserved/UserInfoEndpoint.java:170,200; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/error/ErrorResponseWriter.java:341-351
   - QR-161 (LOW) — 'An empty allowlist discloses nothing' is inaccurate: user-info always returns the session metadata member (expires_at, auth_time, acr) — at doc/configuration/authentication-and-oidc.adoc:710-712; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/reserved/UserInfoEndpoint.java:170-174
   - QR-191 (LOW) — The contributor guide says the sealed ID token serves only RP-initiated logout; user-info and the portal read it too — at doc/development/bff-cookie.adoc:319-323; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/quarkus/BffRuntimeProducer.java:582
   - Skills: pm-dev-java:java-core, pm-dev-java:java-quarkus, pm-dev-java:java-security
   - Persona: implementer
4. **Pending logins onto the library's pending-authorization store.** Replace `bff/pending/` with the library's `PendingAuthorizationStore` (`CLIENT-37`). The gateway supplies the source key (IPv6 as its /64) and the secret binding value in a cookie (`SameSite=None; Secure` for `form_post`). The gateway's own single-use tests are deleted with the code; the single-use property is asserted once, end to end, through the callback.
   Acceptance checks:
   - QR-057 (MEDIUM) — The single-use atomicity of the pending-authorization store's consume/store is guarded by a monitor but has no concurrency test that would fail if that monitor were removed — at api-sheriff/src/test/java/de/cuioss/sheriff/gateway/bff/pending/PendingAuthorizationStoreTest.java; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/pending/InMemoryPendingAuthorizationStore.java:170,194
   - QR-109 (LOW) — Four session/logout tests do not exercise what their names assert — at api-sheriff/src/test/java/de/cuioss/sheriff/gateway/bff/reserved/ClaimAllowlistFilterTest.java:118-124; api-sheriff/src/test/java/de/cuioss/sheriff/gateway/bff/pending/PendingAuthorizationStoreTest.java:718-721; api-sheriff/src/test/java/de/cuioss/sheriff/gateway/bff/logout/RpInitiatedLogoutTest.jav
   - Skills: pm-dev-java:java-core, pm-dev-java:java-security, pm-dev-java:junit-core
   - Persona: implementer
5. **RP-initiated logout onto the library's logout step.** Replace the state handling of `bff/logout/RpInitiatedLogout` with the library's logout step (`CLIENT-39`, `SessionLogout`). Decide and record the two named differences first: ADR-0033 there revokes the refresh token and then the access token, where ADR-0080 here revokes the refresh token only; and the library's WARN latch is one flag per step instance, not one per failure reason.
   Acceptance checks:
   - QR-159 (LOW) — An omitted oidc.logout.post_logout_redirect_uri falls back to an undocumented gatewayOrigin + "/" for which no logout-return leg is registered — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/quarkus/BffRuntimeProducer.java:1672-1674; doc/configuration/authentication-and-oidc.adoc:769-771
   - QR-165 (LOW) — The logout-state cookie lives 60 seconds, which no operator page states, and a slower return from the IdP ends in a bare 400 instead of logout.final_redirect — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/quarkus/BffRuntimeProducer.java:375 (LOGOUT_STATE_TTL); api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/logout/RpInitiatedLogout.java:338-345; doc/configuration/authentication-and-oidc.adoc:769-774; doc/user/bff-session.adoc:1040-1045
   - Skills: pm-dev-java:java-core, pm-dev-java:java-security
   - Persona: implementer
6. **ADRs, threat model and operator documentation.** Amend, never delete, ADR-0018, ADR-0043, ADR-0046, ADR-0058 and ADR-0080 for what the library now owns; move threats BFF-20 and BFF-21 as the amended ADRs decide; update the session pages and `doc/LogMessages.adoc`; cite Token Sheriff's ADR-0033.
   - Skills: pm-documents:ref-asciidoc, pm-documents:ref-documentation, plan-marshall:manage-adr
   - Persona: documenter

**Done when:**

- `bff/session/InMemorySessionStore`, `bff/refresh/TokenRefreshCoordinator`, `bff/reserved/ClaimAllowlistFilter` and `bff/pending/InMemoryPendingAuthorizationStore` no longer exist in the gateway, or the landing message names, per class, the library gap that keeps it.
- QR-014: with a live session whose stored ID token has expired, user-info and the signed-in portal answer 200; the test fails at `bfe8a7e3` and passes after.
- QR-016: a session whose access token expired more than two minutes ago is refreshed on its next request; the test fails at `bfe8a7e3` and passes after.
- For each of the other thirteen findings the landing message states one of: no longer reproduces (test named), fixed in the gateway glue (commit), reported to Token Sheriff (inbox message named), or deferred (reason and owner).
- The sealed-cookie mode passes its existing integration tests through the binding seam, and the operator guide states the in-flight-request limit of a cookie binding.
- `verify -Ppre-commit`, `verify` and `verify -Pintegration-tests -pl integration-tests -am` are green through the executor, and the tree carries no unattributed gate churn.
- The pull request's open Sonar read at the head lists zero new-code issues and zero hotspots left to review, with the rules left open named. A failed read is recorded as `unknown`, never as `0`.

## Standing Constraints

- Token Sheriff stays at the version PLAN-03 pinned; this plan changes no dependency version. Adding the `token-sheriff-session` artifact is a new dependency and needs the operator's explicit approval before the first commit that adds it.
- Pre-1.0 rules of `CLAUDE.md` apply: the gateway copies are deleted, not deprecated; configuration keys may change, with the change named in the pull request.
- A defect that the library shares is not patched around in the gateway: it is filed to Token Sheriff (inbox finding to its open epic, or an issue when that epic is archived) and named in the landing message.
- Fail closed: a session state the adopted path cannot decide ends the session rather than relaying.
- Tests: JUnit 5, AAA, CUI generators, no Mockito, PowerMock or Hamcrest; positive and negative case per behaviour.
- New INFO/WARN/ERROR log lines use `LogRecord` and are documented in `doc/LogMessages.adoc`; no token value is logged.
- The pull request stays under 150 changed files; if the move would exceed that, land the session core and refresh first and report the rest as deferred.
- Sonar: an open finding is fixed in a pushed commit, or dismissed only on the operator's selection, recorded as `operator-selected: {issue-key}: {reason}` and transmitted through `plan-marshall:workflow-integration-sonar:sonar_rest transition`. An `undecidable` read blocks the merge.

## Claim Labels

- OBSERVED: Token Sheriff's ledger names the gateway code each of its shipped plans retires (pending logins, user-info, session core, refresh disposition, logout step) and keeps the sealed-cookie mode in the gateway behind the binding seam — read at TokenSheriff `.plan/orchestrator/client-framework-aspects/epic.md` § hand-off notes (lines 454-527, read 2026-12-25)
- OBSERVED: Token Sheriff 0.9.11 is not tagged; the latest release is 0.9.10 and the gateway pins 0.9.10 — read at TokenSheriff `.plan/orchestrator/client-framework-aspects/resume_anchor.md` and `pom.xml` § `version.token-sheriff` (line 63)
- OBSERVED: the session module on Token Sheriff `main` carries `SessionRefreshCoordinator`, `SessionInfoView`, `SessionInfoClaimSource`, `ServerSessionBinding` and `SessionCookieBinding` — read at TokenSheriff `token-sheriff-session/src/main/java/de/cuioss/sheriff/token/session/` at `711f60bb`
- OBSERVED: the fifteen findings listed under Deliverables were confirmed by the adversarial verification of the review at `1547a67d` — read at `.plan/orchestrator/quality-report-2026-12/archive/quality-report/findings.adoc` § `QR-NNN`
- HYPOTHESIS: the library's session-info path serves a live session whose ID token has expired (QR-014 does not reproduce there) — confirm/refute at TokenSheriff `token-sheriff-session/src/main/java/de/cuioss/sheriff/token/session/ValidatedIdTokenClaims.java` § `claims` and `SessionInfoClaimSource.java` (verify-at-outline)
- HYPOTHESIS: the library's refresh path reads the access-token expiry without validating the expired token (QR-016 does not reproduce there) — confirm/refute at TokenSheriff `token-sheriff-session/src/main/java/de/cuioss/sheriff/token/session/ServerSessionBinding.java` § the near-expiry check (lines ~532-557) (verify-at-outline)
- HYPOTHESIS: the released 0.9.11 API equals what `main` carried at `711f60bb`; Token Sheriff's PLAN-21 was still running then — confirm/refute at the 0.9.11 release notes and the released `token-sheriff-session` sources (verify-at-outline)
- HYPOTHESIS: the gateway's sealed-cookie mode fits the library's `SessionCookieBinding` seam without a library change — confirm/refute at `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/cookie/SealedSessionCookieCodec.java` and TokenSheriff `SessionCookieBinding.java` (verify-at-outline)

## Expected Surface

- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/session/`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/refresh/`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/pending/`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/bff/session/`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/bff/refresh/`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/bff/pending/`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/bff/reserved/`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/bff/logout/`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/reserved/UserInfoEndpoint.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/reserved/ClaimAllowlistFilter.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/reserved/CallbackEndpoint.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/reserved/LogoutEndpoint.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/logout/RpInitiatedLogout.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/BffLogMessages.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/cookie/SealedSessionCookieCodec.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/quarkus/BffRuntimeProducer.java`
- OBSERVED: `api-sheriff/pom.xml`
- OBSERVED: `doc/LogMessages.adoc`
- OBSERVED: `doc/security-threat-model.adoc`
- OBSERVED: `doc/configuration/authentication-and-oidc.adoc`
- OBSERVED: `doc/user/bff-session.adoc`
- OBSERVED: `doc/development/bff-cookie.adoc`
- OBSERVED: `doc/adr/`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/cookie/CookieSessionBinding.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/GatewayEdgeRoute.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/error/ErrorResponseWriter.java`
- OBSERVED: `doc/variants/03-bff-cookie.adoc`

## Dependencies and Sequencing

- Depends on: PLAN-03
- External dependency: Token Sheriff 0.9.11 on Maven Central (cut by the operator after `client-framework-aspects` is archived).
- Overlaps with: PLAN-01 (`bff/logout/`, `BffRuntimeProducer.java`), PLAN-02 (`CallbackEndpoint.java`) and PLAN-04 (`bff/reserved/`) of this epic, and PLAN-05 of the epic `quality-report-2026-12` (`bff/reserved/`, `BffRuntimeProducer.java`, the session pages). Run after all of them have landed.
- Adjacent to: `BffRuntimeProducer.sessionSatisfiesChallenge` and the step-up sequence in `bff/login/ScopedEngineFlows`, which Token Sheriff's notes also name as deletable; they are not in this plan and stay an epic Watch.

## Hand-Off Command

```text
/land-spec .plan/orchestrator/api-sheriff-tokensheriff-dedup/plans/PLAN-05-adopt-token-sheriff-session.md
```

Append `effort=<level>` to name the effort. The queue row's lane is `runbook`.

## Write-Boundary

The plan implementing this spec touches only its own repository source and tests. It creates and edits
NO file under `.plan/orchestrator/` other than its own `inbox/{sender}-{seq}` message. The orchestrator
owns every other ledger write. The plan reports its outcome through its PR and its inbox message. See
`persona-plan-orchestrator/standards/orchestration-model.md` § Ledger Write-Boundary.
