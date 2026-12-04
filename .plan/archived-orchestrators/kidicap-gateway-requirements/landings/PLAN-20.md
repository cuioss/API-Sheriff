# Landing Analysis: PLAN-20 — Upstream-Signalled Step-Up

epic: kidicap-gateway-requirements
workstream: WS-04
pr: #676 (https://github.com/cuioss/API-Sheriff/pull/676)

> Landing record for one shipped plan. Written by `analyze` (inbox scan, 2026-12-01) from
> `plan-20-upstream-signalled-step-up-001.md`, corroborated against git, the CI abstraction and the
> plan's own archived artifacts. A pasted claim is a lead, never a fact.

## Deliverable Fidelity vs Spec

Merge: squash `52e895a126ad5fb591e177e8fdfd38db90960b85` through the merge queue (104 files, +11533 / -1006), read through `ci pr view` (`state: merged`).
`inbox landing-check`: `complete: true`, no missing keys. `deliverables_done=10` of `10`.

| Deliverable (spec) | Verdict | Evidence |
|--------------------|---------|----------|
| Measurement step (clean-main `verify -Ppre-commit`) | executed, **not reported in the landing message** | the plan's `status.json` `gate_measurement` (archived plan `2026-12-01-plan-20-…`): `dirty tree: 397 files, of kind import blank-line removal` (175 main + 222 test, 397 deletions, 0 insertions), all attributed to `org.openrewrite.java.OrderImports`, base `ea109224` == `origin/main`, exit 0 in 1066 s, reverted, not fixed. The narrative carries no typed line, the spec asked for one |
| 1 Edge integration | shipped-modified | `bff/challenge/UpstreamStepUp`, `UpstreamChallenge`; leg in `edge/terminal/TerminalDispatch` (:286-308); ONE opt-in key `auth.upstream_step_up` (off by default, per policy block) read by `BffRuntime.decideUpstreamAnswer` and `UpstreamStepUpRules`; the two inert keys deleted and refused at load (`ConfigLoaderTest` `RemovedStepUpKeys`, one case each) |
| 2 Refresh-first with replay | **shipped-modified (narrowed)** | replay is GET/HEAD with no positive declared length only (`DispatchStage` :340 `BODYLESS_METHODS`); the spec's "all methods, body buffered" was the 2026-11-25 option (a), shipped is option (b) and narrower (OPTIONS and DELETE also go to the browser step-up). ADR-0086 and `doc/user/bff-session.adoc` state it |
| 3 Browser step-up for API calls | shipped | `StepUpEndpoint` upstream trigger, `StepUpCompletionPage` (one inline script under a fresh 128-bit nonce, `postMessage` with fixed literals and the gateway origin as target) |
| 4 Callback error handling | shipped for the widening leg; **RFC 9470 leg unverified** | see L2-1 below |
| 5 Loop guard | shipped-modified | the guard is per request (one upstream-signalled refresh, one replay, possibly the session stage's own pre-dispatch refresh, so up to two refreshes); no cross-request counter, documented in the `UpstreamStepUp` Javadoc |
| 6 Silent-satisfaction seam | shipped | `sessionSatisfiesChallenge` / `alreadySatisfied` terminal 403 (`UpstreamStepUp` :277) |
| 7 Tests | **partial** | no Keycloak IT for acceptance row (a); `BffUpstreamStepUpIT` Javadoc says so itself. Rows (b), (c), (d) have ITs |
| 8 Documentation | shipped, one ADR left stale | ADR-0086 (new), ADR-0019, 0057, 0081, user and configuration docs; ADR-0018 still says the boot does not canonical-check the callback and logout paths (:445) and "judges four keys" (:92) |
| 9 (dropped 2026-10-02) | dropped | nothing to do |
| Added, unplanned | shipped, consistent | per-flow callback binding (four `__Host-sheriff-binding[-1..-3]` slots), callback and logout-return URI boot rules (no path, or an encoded `/` `\`), cookie-header headroom 512 to 722 derived from `BindingCookieCodec.SLOT_COUNT`, `oidc.session.cookie_name` refusing all four names, `step_up_url` of the gateway-declared leg now path-only (ADR-0081), config-validation workflow extended |

## Three-Layer Analysis

- **Dispatch:** one read-only leaf (`execution-context-level-3`, `orchestrator.analyze` surface), reason: a 104-file landing whose merged code is the depth the dispatch rule exists for; the leaf read the spec and the narrative as data from the scratchpad and wrote nothing.
- **Re-read by the orchestrator at `file:line` before recording** (all at `main` = `52e895a1`): L2-1 (`StepUpCoordinator` :210-225, `CallbackEndpoint` :535-550, and `git grep StepUpResultVerifier` over `api-sheriff doc integration-tests` finds nothing), L1-1 and L2-2 (`BffUpstreamStepUpIT` Javadoc :129-143, `UpstreamStepUp` :270-280, `TokenRefreshCoordinator` :1085-1092), the ADR-0018 lines :92 and :445, `DispatchStage` :340, the three self-resolved LogAsserts (`UpstreamStepUpTest` :280, :313, :333), `TerminalDispatch` :286-308 (the shape of the not-shown release lead), the race pin (`UpstreamStepUpTest` :584-590). **Not re-read, recorded on the leaf's reading:** the WWW-Authenticate parser bounds, the completion-page headers, the binding-slot semantics, the nine removed-assertion diffs, and the `StepUpEndpoint` refusal-to-"refused"-page mapping (only its :298 comment was read).
- **Verdict:** layer 1 findings; layer 2 findings; layer 3 findings (two `not shown by reading` leads, no blocker).

### Layer 1 — Specified

| Finding | Claim | Verdict | Polarity | Evidence |
|---------|-------|---------|----------|----------|
| L1-1 (major) | The spec's refresh-first premise ("A may be narrower than S, refresh with A ∪ {s}") cannot be produced on the shipped stack: S = A after a login, a widening sets both to the grant, a scope-driven refresh only removes from S, so a challenged scope inside S is always inside A, which is the terminal-403 branch. The headline refresh-and-replay leg is reachable only if an IdP's non-scope-driven refresh narrows A | checked (re-read) | refutes | `BffUpstreamStepUpIT` Javadoc "What this suite does NOT prove"; `UpstreamStepUp` :277; `TokenRefreshCoordinator` :1089 |
| L1-2 (minor) | Deliverable 2's "all methods" and the Source's "may replay any method" are not met: shipped is GET/HEAD only | checked (re-read) | refutes | `DispatchStage` :340. Operator-accepted 2026-11-27, narrower than downstream message 009 |
| L1-3 (minor) | Deliverable 5's "one refresh and one browser step-up per scope per request" is not what shipped (per-request guard, browser step-up is an answer not a counter) | checked | refutes | `UpstreamStepUp` class Javadoc |

**Layer 1 verdict:** findings — 3. No corpus claim of a staged spec carries these (PLAN-20 is no longer staged and the findings name its deliverable text, not a Claim Labels bullet), so `corpus set-verdict` persists nothing.

### Layer 2 — Implemented

| Deliverable | Code trace | Test that can fail | Unexplained file / unborne claim | Verdict |
|-------------|------------|--------------------|---------------------------------|---------|
| RFC 9470 browser leg (3, 4) | `CallbackEndpoint` :542-545 merges whatever ID token returns; `StepUpCoordinator` :218 builds a `Widening` that carries no `acr_values` or `max_age` | none for a non-satisfying `acr` or a stale `auth_time` | **L2-1 (major):** `StepUpResultVerifier` (engine 0.9.10) is referenced nowhere; the 2026-11-22 spec banner and the closed TokenSheriff audit both said this plan wires it. A non-satisfying `acr` is merged, the completion page says `completed`, the retried call is challenged again | checked (re-read), refutes |
| 7 Tests | `BffUpstreamStepUpIT` rows (b), (c), (d) | row (a): `UpstreamStepUpTest`, `GatewayEdgeRouteUpstreamStepUpTest` with a scripted refresh seam | **L2-2 (major):** no Keycloak IT for row (a); unreachable on this stack (L1-1) | checked (re-read), refutes |
| 8 Docs | ADR-0086 and docs | — | **L2-3 (minor):** ADR-0018 :92 and :445 contradict `ReservedPathRules.validateCallbackAndLogoutPaths` / `validateReservedPathsDistinct`; the ADR is not in the diff | checked (re-read), refutes |
| Measurement step | plan `status.json` | — | **L2-4 (minor):** the typed line is missing from the landing message (the measurement itself is recorded in the plan) | checked, refutes |
| Carried: duplicate and canonical reserved-path rules | `ReservedPathRules` | `ReservedPathRulesTest`, `ReservedPathRegistryTest` | none | checked, confirms |
| Carried: cookie-size re-measure | docs updated at the eleven-field layout | — | figures not verifiable by reading | not_shown_by_reading |
| Carried: new step-up path default vs the build-time context-path defect | no new default (the step-up URL shares `StepUpEndpoint` and `oidc.step_up.path`) | — | recorded in the archived outline, not in the repository | checked |
| Carried: race of a refresh against a widening | `NoSession`, 401 `TOKEN_MISSING`, no clearing cookie | `UpstreamStepUpTest` :584-590, `TokenRefreshCoordinatorTest` | the coordinator-level row (stores nothing, rotated refresh token abandoned unrevoked) was not re-read | partly re-read |
| Deleted keys | `OidcConfig.StepUp` holds the path only, schema `additionalProperties: false` | `ConfigLoaderTest` `RemovedStepUpKeys` | none | checked, confirms |

Nine removed-assertion rows (operator-accepted during the run): diffed by the leaf, no control lost in any (signature refactors, and the coordinator no longer replays or redirects). Not re-read by the orchestrator.

**Layer 2 verdict:** findings — 4 (two major).

### Layer 3 — Correct

| Defect | File:line | Triggering input | Effect | Severity |
|--------|-----------|------------------|--------|----------|
| L3-1 | `CallbackEndpoint` :542 | every widening merge takes `claim(idToken, acr)`, which is null when the new ID token has no `acr` | the loop guard (`BffRuntimeProducer.sessionSatisfiesChallenge`) can judge a satisfied session unsatisfied and send a browser step-up instead of the terminal 403. Predates PLAN-20, now documented (`doc/user/bff-session.adoc` :749), TASK-30 stayed blocked and the operator kept the code | minor |
| L3-2 | `CallbackEndpoint` :545 / `StepUpCoordinator` :218 | an RFC 9470 re-drive requests `oidc.scopes`, the merge sets active and granted to that grant | a session widened beyond `oidc.scopes` loses the extra scopes; other tabs fail once and self-heal. Accepted in ADR-0086 | minor |
| L3-3 | `UpstreamStepUpTest` :279-281, :313, :333 | renumbering `ApiSheriff-155` | the three LogAsserts resolve the identifier from the record itself, so they stay green; the id is pinned only by `doc/LogMessages.adoc` and the catalogue test | minor |
| L3-4 | `StepUpEndpoint` :300 (leaf reading, the mapping not re-read) | any `UPSTREAM_ERROR` out of the push, including a timeout | answered as the "refused" completion page: the application is told to stop although the cause may be transient. Documented | minor |

**Layer 3 not shown by reading** (leads, each needs a run):
- L3-5 `TerminalDispatch` :290 and :305: if `decideUpstreamAnswer` or `decideReplayedAnswer` throws a non-`GatewayException` (a session-binding or refresh-seam fault) the held challenged or replayed `HttpClientResponse` is never reset; the held response is unpaused and unbounded while a blocking token-endpoint refresh runs. Before this change nothing ran between dispatch and relay.
- L3-6 `TerminalDispatch` :304: the replay dispatches with `EndedBody` and a fresh `BodylessMethodWatch`; a body byte on an HTTP/2 GET or HEAD during the replay window reaches `lateViolation`, but `abortAction` resets the first (discarded) attempt, not the replay; a client departure during the replay is unseen.
- L3-7 `UpstreamStepUp` :391: a bare RFC 9470 challenge naming neither `acr_values` nor `max_age` is in bounds, so the browser leg yields `step_up_url` `<path>?` with an empty query; `StepUpEndpoint` reads that as the route trigger, not the upstream trigger, and the popup gets a 302 and no `postMessage` (the application waits for its timeout). Whether the engine parser returns a challenge for a bare header was not read.
- L3-8 `TerminalDispatch` :295: a challenge answered while a large body is still streaming throws through `answerInstead`, outside `dispatchMarkingUnreadBody`, so no `ConnectionRetirement` mark is made; edge tests send only a small body.

**Held by reading (confirms):** the parser never throws and bounds every part (8 tokens of 128 characters, `max_age` 0..999999999, `acr_values` 1024); `step_up_url` is built only from validated, percent-encoded tokens on the configured path with no request query, so no open redirect and no raw upstream text in any log, header or 403 body; one refresh and one replay per request, the replay answer never refreshes or replays again; WebSocket, gRPC, asset and redirect routes never consult the leg; the completion page reflects nothing (CSP `default-src 'none'`, nonce, `frame-ancestors 'self'`, no-store, no-referrer); the per-flow binding consumes atomically with a constant-time state compare and clears the consumed slot.

**Layer 3 verdict:** findings — 4 minor, plus 4 not shown by reading. No blocker. Reported to the operator in the same turn.

### Conformance to the Project's Own Rules

| Rule source | Rule | Verdict | Evidence |
|-------------|------|---------|----------|
| CLAUDE.md § Logging | `%s`, LogRecord ranges, documented, asserted | deviates | `ApiSheriff-155` is in range and in `doc/LogMessages.adoc` :117, but its asserts self-resolve the identifier (L3-3) |
| CLAUDE.md § Javadoc | `@since`, thread-safety | conforms | new public types carry both |
| CLAUDE.md § Javadoc | `package-info.java` | conforms | `bff/challenge/package-info.java` |
| CLAUDE.md § Testing | no Mockito, PowerMock, Hamcrest | conforms | none in the added lines |
| CLAUDE.md § Testing | a key that parses must act | conforms | `auth.upstream_step_up` key-on versus key-off edge tests; removed keys refused at load |
| CLAUDE.md § Pre-1.0 | no `@Deprecated`, delete directly | conforms | the two keys removed outright |
| CLAUDE.md § Pre-Commit | zero compiler warnings | not_shown_by_reading | no build was run; added `@SuppressWarnings` are Sonar-only with rationale |
| CLAUDE.md § Security | validate input, no sensitive data in logs | conforms | route id and challenge kind only |
| CLAUDE.md § Documentation | behaviour changes carried into docs and ADRs | deviates | ADR-0018 left stale (L2-3) |

## Metrics and Anomalies

- Tokens: 82,537,373. Duration: `total_wall_seconds` 446,193 (about 5.2 days of wall clock across finalize waits).
- Harness `claude`, model `claude-sonnet-5-5`, effort `low`, plugin and executor 0.1.2184.
- Anomalies: the merge passed on three operator re-fire waivers; the measurement line was dropped from the landing message; scope grew in finalize (per-flow binding, URI boot rules).

## Routing and Merge Behavior

- Review: CodeRabbit reviewed `41b4ae00`, then auto-paused (hourly allowance); the merge head was `92256bbe`, which no bot reviewed. `code-review`, `functional-review` and `finalize-step-simplify` were last validated at `3659f798`, `3659f798` and `6134ca1d`; the operator waived each re-fire (`step.branch-cleanup.head_binding_waived`). `unresolved_review_threads=0`, `review_body_findings_total=5`, handled 5; eleven review-body and issue-comment rows carry no thread. These numbers were NOT re-read against the provider by this analysis (the pull request is merged and its head branch is gone); recorded as not re-verified, not as a difference. **This three-layer read of the merged code is the review of record for `92256bbe`.**
- CI/merge: merge queue; at the merge head 25 checks read through `ci checks status`: all green or skipped (Maven Build, Integration Tests incl. `integration-tests / test`, SonarCloud, OpenRewrite dirty-tree report, Offline configuration check, dependency review). **The PR-attached post-merge `Performance Benchmark` run finished `SUCCESS`** (it was still in progress when the plan ended). **The main-branch Maven Build push run for `52e895a1` (with `deploy-snapshot`) is not readable through the CI abstraction and stays an operator check.**
- Sonar: `sonar_open_new_issues=0` per the landing, gate OK; not re-read (the head branch is gone).
- Not run before the merge: the Playwright suite (`demo-client`, `e2e-demo` profile) including `demo-client/tests/05-cookie-size-budget.spec.js` against the four-slot binding.

## Reconciliation Actions

- [x] row `status` → `shipped`
- [x] row `pr` stamped `676`; `landing` stamped `landings/PLAN-20.md`; `plan_marshall_plan_id` already `plan-20-upstream-signalled-step-up`
- [x] epic.md narrative reconciled (queue annotation, open defects and watches, decisions)
- [x] follow-up staged: the closing fix-and-cleanup plan, which carries every finding above that is a fix
- [x] resume anchor updated, `queue-view.md` regenerated

## Follow-Ups

- L2-1 (RFC 9470 result unverified), L1-1 and L2-2 (refresh-first leg unreachable and unproven), L2-3, L3-3, L3-5..L3-8 and the unreported measurement all go to the closing fix plan (see its spec).
- Accepted as documented limits, no fix: L1-2 and L1-3 (narrowed replay, per-request guard), L3-1, L3-2, L3-4; the plan's own limits (a fifth flow replaces the first binding slot's proof, two starts before either answer share a slot, server-mode overlapping step-up callbacks can refuse the later one because the session cookie is re-issued on a merge, a spent proof counts toward the four until its cookie expires).
- The downstream is owed one message, the operator's to relay: AS-14 (downstream `-006` and `-009`) shipped with a bodyless-only replay (GET and HEAD without a body), narrower than the all-methods replay `-009` described; a body-bearing request, OPTIONS and DELETE take the browser step-up with a `step_up_url`.
