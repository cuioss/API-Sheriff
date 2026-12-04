# Landing Analysis: PLAN-36 — Closing Fix and Cleanup Pass

epic: kidicap-gateway-requirements
workstream: WS-04
pr: #684 (part 1, `93a4fc6a`, merged 2026-12-03) and #683 (part 2, `13ab3cbb`, merged 2026-12-04)

> Analyzed 2026-12-04 from inbox message `plan-36-closing-fix-and-cleanup-pass-001.md`, corroborated
> against git, the CI abstraction, the archived plan
> `.plan/local/archived-plans/2026-12-04-plan-36-closing-fix-and-cleanup-pass` and the code at
> `13ab3cbb`. #682 (`64fd737e`, the separate formatter pull request of deliverable 1) precedes both.

## Deliverable Fidelity vs Spec

All 11 deliverables trace to merged code. Outline decisions by the operator (archived `decision.log`
[0f9114]): D1 separate formatter PR; D4 keep the refresh-first leg and prove it with a scripted
identity-provider IT; D8g soften the SVG wording; D2 reuse `SESSION_WIDENING_REFUSED` with a new
reason.

| Deliverable (spec) | Verdict | Evidence |
|--------------------|---------|----------|
| D1 gate idempotence | shipped-modified | #682 (397 deletions) plus the committed `AuthConfig.java` column-0 form; clean gate run recorded at `9e468c56` in `build-gate-discipline.adoc` :56-62, not re-established at `13ab3cbb` |
| D2 verify the RFC 9470 result | shipped-as-specified | `CallbackEndpoint` :563-569 refuses before the only `persistReissuingCookie` call (:592); reuses `ApiSheriff-131` (operator decision) |
| D3 four upstream-leg leads | shipped, two pins incomplete | `TerminalDispatch` :355-405; L2-1, L2-2 |
| D4 refresh-first leg | shipped as decided | `BffUpstreamStepUpReplayIT`; ADR-0086 |
| D5 production hygiene | shipped, (f) partly | L2-3 |
| D6 test hardening | shipped, (f) partly | L2-4 |
| D7 config and boot-rule hygiene | shipped; several premises already met at base | L1-2..L1-5 |
| D8 docs truth-up | shipped, two sites open | L2-5, L2-6 |
| D9 breaker-identity ADR | shipped-as-specified | ADR-0087 |
| D10 dependency drop and dedup | shipped; the CIDR dedup carries a defect | L3-1 |
| D11 access log | shipped-modified | boot check is a parity check in `ConfigProducer`, not a concern-class rule (recorded in ADR-0088); off by default; non-default context path untested (L3 lead) |

## Three-Layer Analysis

- **Dispatch:** one read-only leaf (`execution-context-level-3`) over `64fd737e..13ab3cbb` (175 files) — reason: the epic's last plan, no in-house review after the final merge and review-fix commits, no dedicated security review. The leaf reported one call of its own (a `git diff` naming a `.plan/` file, against its instruction) that the permission classifier denied; nothing was read through it, and the two `.plan/project-architecture` files stay unread by the analysis.
- **Verdict:** layer 1 findings; layer 2 findings; layer 3 findings (and not shown by reading).
- **Re-read:** the orchestrator re-read the `checked` points listed below at HEAD `13ab3cbb`. L3-1 and L3-2 were leads in the leaf's report and were settled by the orchestrator from library bytecode (`javap`, cui-http 3.2, token-sheriff-client 0.9.10). Nothing was run.

### Layer 1 — Specified

| Finding | Claim | Verdict | Polarity | Evidence (file:line) |
|---------|-------|---------|----------|----------------------|
| L1-1 | D1: all 397 dirty files are `OrderImports` drift | checked | refutes | `build-gate-discipline.adoc` :45-75: `AuthConfig.java` also carried an `AutoFormat` record de-indent |
| L1-2 | D7(e): `jwks_path` defaults to `/auth/jwks` | checked | refutes | `OidcConfig` :601 `/bff/jwks` |
| L1-3 | D6(c): the `ApiSheriff-147` assert is weak | checked | refutes | `RpInitiatedLogoutTest` :94, :155-160; file untouched |
| L1-4 | D7(a)-(c): ranges unguarded, sites echo raw | checked | refutes | `TokenValidationRulesJwksRefreshTest` `DocumentedRange`; `RefusalEchoEscapingTest` :136-210; both untouched |
| L1-5 | D8: jitter wording, BFF-09 row, since tags still open | checked | refutes | `UpstreamGuards` :72-76, BFF-09 row, `SessionBinding` :360-366 |

**Layer 1 verdict:** findings — 5

### Layer 2 — Implemented

| Deliverable | Code trace | Test that can fail | Unexplained file / unborne claim | Verdict |
|-------------|------------|--------------------|---------------------------------|---------|
| L2-1 D3(a) | `TerminalDispatch` :369-376 releases the replayed response | none observes it (`GatewayEdgeRouteUpstreamStepUpTest` loop-guard test and `assertAnsweredInstead` :576 assert the answer only) | | checked |
| L2-2 D3(b) | a late HTTP/2 body byte resets the client stream, replay not ended | the test (:467-500) never asserts the replay stays open or is bounded | | checked |
| L2-3 D5(f) | `BackchannelLogoutReceiver` :45-66 records the 5 s per-call hold | per-call bound only; no bound on concurrently held requests recorded | | checked |
| L2-4 D6(f) | `bff-cookie.adoc` :341: one Playwright run, 2026-12-02 | | before both merges; the landing message carries no Playwright result and no gate measurement line, both required by the spec | checked |
| L2-5 D8(c) | ADR-0080 link list | | no link to ADR-0071 | checked |
| L2-6 D8(g) | `terminal-actions-and-protocols.adoc` :36 | | still a plain "100 ms delay" | checked |
| L2-7 verify-first clause | | | the landing message names none of the refuted or already-met premises (L1-1..L1-5) | checked |

**Layer 2 verdict:** findings — 7

### Layer 3 — Correct

| Defect | File:line | Triggering input | Effect | Severity |
|--------|-----------|------------------|--------|----------|
| L3-1 | `TcpPeerGate.Cidr.parse` / `ForwardedTrust` :87-92; pinned by `EdgeRulesTest` :536-541 | `trusted_proxies: ["192.0.2.0 /24"]` or `"192.0.2.0/ 24"` | boot validation accepts it; cui-http `CidrRange.parse` strips only the whole entry and throws `IllegalArgumentException` at `ForwardedTrust.of` (`GatewayEdgeRoute` :441, `BffRuntimeProducer` :957). The boot fails without a located refusal and the offline check reports the file valid. Before this landing the entry was refused with a located message. Fail-closed. Spaces only around the whole entry work | major (fail-closed) |
| L3-2 | `BffRuntimeProducer` :758-761 `new StepUpResultVerifier(clock, Duration.ZERO)` | upstream challenge with `max_age=0` (admitted, `UpstreamChallengeTest` :318) or a very small value, or an identity-provider clock behind the gateway | the verifier refuses when whole-second `now - auth_time` exceeds `max_age`; with `max_age=0` the step-up passes only when authentication and verification fall in the same second, otherwise it is refused (`step-up-not-satisfied`). Fail-closed; no callback test at the boundary | major (fail-closed) |
| L3-3 | `ConfigProducer` :64-66 | | class Javadoc names `renderForMessage`; the code (:263) uses `renderForLog` | minor |
| L3-4 | `TopologyResolver` :256-280 | malformed topology URL or placeholder | only the unresolved-alias refusal renders the alias bounded; these format it raw and rely on the boot sink's escaping | info |

**Layer 3 confirmed by re-read:** the step-up gate precedes the only merge write (D2); both held responses are released on every exit but relay (D3(a)); the S4449 finding at `ConfigProducer` :264 is a false positive (`configVersion` :378-381 is non-null on every path) and carries no `NOSONAR`; the access-log boot parity compares the switch always and every projected key while on; the shared cookie read keeps first-crumb-wins (`GatewayCookies` :186-199).

**Layer 3 not shown by reading:**
- Access log on a non-default context path: proven by test for `/` only (`observability-and-errors.adoc` :436-439, `AccessLogRedactionTest` :84-91). Whether a `/gw` build writes any line needs a run.
- Whether a late HTTP/2 body byte arriving during the refresh stops the replay from being dispatched with the new token.
- Whether control characters in a request path can reach the access-log line, which passes through no gateway escaper.
- Whether the numeric bound on a joined single-flight refresh is acceptable (engine defaults not read).

**Layer 3 verdict:** findings — 4; not shown by reading — 4

### Conformance to the Project's Own Rules

| Rule source | Rule | Verdict | Evidence |
|-------------|------|---------|----------|
| CLAUDE.md § Pre-1.0 | no deprecation or shim | conforms | `NeutralTlsConfigSource` renamed outright (leaf) |
| CLAUDE.md § Dependency Management | no dependency added | conforms | `token-sheriff-client-quarkus` dropped (leaf) |
| CLAUDE.md § Testing | no Mockito/Hamcrest; no markers | conforms | leaf `git grep` |
| CLAUDE.md § Sonar | fix or suppress in code with rationale | deviates | S4449 reached `main` without `NOSONAR`, on an operator acceptance |
| spec Standing Constraints | a validator reuses the runtime's normalisation, with a parity test | deviates | L3-1: the parity test covers one of two runtime readers |
| spec Standing Constraints | no merge on waived re-fires | deviates | `finalize-step-simplify` waived at `67f6c399`; functional and code review not re-run after `3cde6ae2`; no security review (operator rulings, `decision.log` [5af584], [da6e7b], [1fb117]) |

## Metrics and Anomalies

- Tokens: 65,683,461 (5-execute 36.3M, 6-finalize 24.0M).
- Duration: 60h0m reported wall, 6h26m worked (n=5/6).
- Anomalies: the combined pull request exceeded CodeRabbit's 100-file limit and was split; `sonar-roundtrip` records "0 finding(s) accepted" while the landing message and `decision.log` [1fb117] record one accepted S4449; 16 accepted test removals/renames in `status.json` (not independently checked); `EdgeAdmissionTest` drain-race control failed once on Java 27 (reported, not re-checked).

## Routing and Merge Behavior

- Review: CodeRabbit; Sourcery skipped on size. Re-read at 2026-12-04T08:09Z with `runbook_lane review-gate` for #683 and #684: 0 unresolved threads, 0 review-body findings, 0 handled. The landing's `unresolved_review_threads=0` matches; its two `review_body_findings_*` values are `unknown`, so the landing is incomplete on them.
- CI/merge: both through the merge queue. #684 checks and its post-merge benchmark run green; #683 checks green and its post-merge benchmark run green (re-read after the first read showed it in progress).
- Main-branch Maven Build for `93a4fc6a` and `13ab3cbb` (including `deploy-snapshot`): **not read** — the CI abstraction cannot select a branch run.
- Sonar: landing `sonar_open_new_issues=unknown`; the post-merge re-read for #683 returned `undecidable` (`head_revision_unavailable`).
- Critical Dependabot alert on `main` (`security/dependabot/6`): reported by the landing, **not verified**.

## Reconciliation Actions

- [x] claim verdicts persisted on the spec (claims 0, 11, 12)
- [x] row `status` → `shipped`; `pr`, `landing`, `plan_marshall_plan_id` stamped
- [x] epic.md narrative reconciled; incomplete-landing defect and follow-ups recorded
- [x] inbox message archived, pair archived
- [x] resume anchor updated, view regenerated

## Follow-Ups

No staged spec is left, so nothing folds. All are recorded in `epic.md` Open Defects; a fix plan is staged only on the operator's word.

- L3-1, L3-2 (reported to the operator).
- S4449 suppression with rationale at `ConfigProducer` :264.
- Access log on a non-default context path; HTTP/2 late-byte replay; access-log path control characters.
- L2-1..L2-6 test pins and doc sites; L3-3, L3-4.
- Reported by the landing: access-log parity key list by hand; `management.tls.enabled` ignores a placeholder; `EdgeAdmissionTest` flake; `TcpPeerGate.Cidr` repeated check; cookie-size figures not reproducible; no security review; Dependabot alert.
