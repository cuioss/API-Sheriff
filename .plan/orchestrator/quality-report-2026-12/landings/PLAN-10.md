# Landing Analysis: PLAN-10 — Land the cui-http 3.4 upgrade and its path-parameter rule

epic: quality-report-2026-12
workstream: WS-01
pr: #758 (merged 2026-12-28T02:26:34Z through the merge queue as `89ab86e5`, final head `bfece843`)

> Landing record for one shipped plan, written by the `analyze` verb on 2026-12-28 after checking the inbox
> message `rb-10-cui-http-3-4-upgrade-001.md` against the merged code, the pull requests, CI and Sonar.

## Deliverable Fidelity vs Spec

| Deliverable (spec) | Verdict | Evidence |
|--------------------|---------|----------|
| 1. Upgrade and the complete failure list | shipped-as-specified | `pom.xml:7` names 2.3.1, no cui-http override; `SecurityConfigurations.java:73` copies `allowPathParameters`; count 30 at `GatewayEdgeRouteTest.java:1049`; 13 bare-upgrade failures listed in the message and in the progress file |
| 2. A `;` follows the profile (QR-003) | shipped-as-specified for proxy routes | `CanonicalPathGuard.java` keeps only `%2f`/`%5c`; `GatewayEdgePathParameterTest`; `SecurityProfileModeIT.PathParameterUnderStrict`. Asset routes: see L3-1 |
| 3. Boot rules and emitted-path review (QR-188) | shipped-as-specified | `LocationPathReview.refusalReason(path, PathParameterPolicy)`; `PathParameterPolicy.java`; `PortalRules.canonicalPathRefusal`; `RouteTableBuilder.pathParameterPolicy` |
| 4. Documentation, threat model, ADRs (QR-194) | shipped-as-specified, one statement incomplete | `security-and-edge-hardening.adoc:863` covers all six points and is linked from the four named places. It does not name the asset exception (L3-1) |

QR-003 is fixed under `strict`, `paranoid` and a gateway-wide `minimal`, and an accepted, documented risk under
`lenient` (operator decision, 2026-12-27). QR-188 and QR-194 are fixed. PR #757 is closed with a comment naming #758.

## Three-Layer Analysis

Read by one read-only agent: by reading, no build, no test run, no write. The orchestrator re-read L1-1, L1-2, L2-1, L3-1 and
L3-2 at the file and line given, and the code behind the four deliverables.

- **Dispatch:** one read-only leaf — reason: 59 files on a security boundary, needing a read not anchored on the lane's report
- **Verdict:** layer 1 findings (2 info); layer 2 findings (1 info); layer 3 findings (1 minor, 1 info)

### Layer 1 — Specified

| Finding | Claim | Verdict | Polarity | Evidence (file:line) |
|---------|-------|---------|----------|----------------------|
| L1-1 | Deliverable 4 says the `forward` header lists compare the exact name. `headers_deny` folds case and `_`/`-`. The lane corrected this and documented the true behaviour | checked | refutes | `forward/ForwardPolicyStage.java:61` |
| L1-2 | Deliverable 2 says `IdpFrontingCanonicalPathTest` pins the split between a literal `;` and `%3B`. It has no `%3B` row and needed no change. The landing does not mention it | checked | refutes | `pipeline/IdpFrontingCanonicalPathTest.java:218,237,247` |

The three hypotheses of the spec are settled as corroborated and stamped on it. **Layer 1 verdict:** findings — 2 (info)

### Layer 2 — Implemented

| Deliverable | Code trace | Test that can fail | Unexplained file / unborne claim | Verdict |
|-------------|------------|--------------------|----------------------------------|---------|
| 1 | `config/model/SecurityConfigurations.java:73` | `GatewayEdgeRouteTest.java:1034,1049` | none | checked |
| 2 | `pipeline/CanonicalPathGuard.java:63` | `GatewayEdgePathParameterTest.java:144,181,206,223` | none | checked |
| 3 | `http/LocationPathReview.java:232` | `BffRuntimeProducerTest.java:589`, `ReservedPathRulesTest.java:1285`, `LocationPathReviewTest.java:186` | L2-1 | checked |
| 4 | `doc/configuration/security-and-edge-hardening.adoc:863` | none (prose) | L3-1 | checked |

L2-1 (info): the message says cui-http admitted `..%3Bx`, so that `LocationPathReview` had to refuse it. The 3.4 pattern
already refuses a two-dot segment followed by `;` or `%3b`; only `.;x` needed the new code. No effect on behaviour.

No file in the diff is unexplained. **Layer 2 verdict:** findings — 1 (info)

### Layer 3 — Correct

| Defect | File:line | Triggering input | Effect | Severity |
|--------|-----------|------------------|--------|----------|
| L3-1 | `asset/PathConfinement.java:80`, `asset/DirectoryAssetSource.java:151`, `asset/UpstreamAssetSource.java:118` | gateway-wide `lenient`, asset route, `GET /assets/app;v=1.js` or `%3B` | The confinement is fixed to `strict`, so the request passes the pre-route check and is answered `404`. Fails closed. The documentation says the profile admits it | minor |
| L3-2 | `config/validation/rule/PortalRules.java:104` | `portal.path` with a `;` on a `lenient` gateway | The boot refuses it as intended, but the text says such a path "can never equal a canonical request path", which is false under `lenient` | info |

L3-1 was not named by the spec either: its list of readers fixed to `strict` omits `PathConfinement`.

**Layer 3 not shown by reading:** none. **Layer 3 verdict:** findings — 2 (1 minor, 1 info)

### Conformance to the Project's Own Rules

| Rule source | Rule | Verdict | Evidence |
|-------------|------|---------|----------|
| Spec, Standing Constraints | `lenient` admits a `;` in a path, as in cui-http | deviates for asset routes | L3-1 |
| Spec, Standing Constraints | only the approved version change; under 150 files | conforms | `pom.xml` diff; 59 files |
| CLAUDE.md § Pre-1.0 Rules | no deprecation, no compatibility code | conforms | signatures changed in place |
| CLAUDE.md § Testing | JUnit 5, no Mockito, positive and negative tests | conforms | new and changed tests |
| CLAUDE.md § Javadoc | public types documented, `@since` | conforms | `PathParameterPolicy.java` |
| CLAUDE.md § Logging, § Security | no request data in new texts | conforms | `LocationPathReview.java:189` |
| CLAUDE.md § Pre-Commit | both gates green | not_shown_by_reading | lane record: `verify` at `2a237eea`; `verify -Ppre-commit` at `bb162bf6`; CI green |

## Minors kept here (no deliverable)

| Finding | Severity | File:line |
|---------|----------|-----------|
| L3-2, boot text of `portal.path` | info | `config/validation/rule/PortalRules.java:104` |
| With `allow_external: true` the path of an absolute `redirect` location on the gateway's own origin is not reviewed: it passes the boot and the request it causes is refused. Older than this plan, fails closed, documented | minor | `config/validation/rule/TerminalActionRules.java:347` |
| `roundTripsPresetThroughTheSeededBuilder` does not round-trip `PARANOID` | info | `edge/GatewayEdgeRouteTest.java:1034` |
| The text "a dot-segment is normalized away by clients" is also given for `.;x`, which an upstream resolves | info | `http/LocationPathReview.java:240` |

## Metrics and Anomalies

- Tokens: unknown (the harness measured none). Model `claude-fable-5-2`, effort not named.
- Duration: about 3.5 hours from the start (2026-12-27T22:56Z) to the merge.
- Anomalies: the local native-image build was killed for lack of memory (exit 137), so the integration-test evidence is CI's.
  `verify -Ppre-commit` rewrote 483 files the branch does not own; reverted.

## Routing and Merge Behavior

- Review: CodeRabbit, 4 threads, all resolved, and 6 body findings. Re-read at 2026-12-28T09:23Z: 0 unresolved threads and 6 body
  findings, equal to the landing. `review_body_findings_handled=6` agrees with the lane's progress file and its answers in the pull
  request. Sourcery did not review (allowance used up; optional).
- No reviewer saw the last commit `bfece843` (two ADR amendments, prose only). The landing says so itself.
- CI/merge: green on the pull request and in the merge queue, no conflict. On `main` at `89ab86e5` every run is green, the snapshot
  deployment and the benchmark included. The Maven Build needed a second attempt: `SniFrontListenerTest` timed out on Java 27 in code
  this plan did not touch. Recorded as a watch.
- Halt-answer provenance: none.
- Sonar: gate OK, new-code coverage 99.1 %, analysis at `bfece843`. `read_open_issues` answers `undecidable`
  (`head_revision_unavailable`) after the merge, so the landing's 0 is not reproduced by that read. The two issues the search still
  lists (`java:S8491`, `java:S1612`) are fixed in the merged code.
- Correction to the landing's residue: the wrong CodeRabbit learning for `doc/adr/**` is removed. CodeRabbit confirmed it at
  2026-12-28T02:06:46Z, before the merge. Nothing to do.

## Reconciliation Actions

- [x] row `status`, `pr`, `landing`, `plan_marshall_plan_id` stamped through `orchestrator queue`
- [x] epic.md: PLAN-10 annotation, PLAN-09 annotation, decision, the #757 watch retired, one watch and one defect added
- [x] PLAN-09 deliverable 2 and its Expected Surface extended by L3-1; its claim count corrected from 11 to 8
- [x] three PLAN-10 hypotheses stamped `corroborated`
- [x] WS-01 charter row, resume anchor and `queue-view.md` updated; message and plan archived

## Follow-Ups

Routed under the plan profile `consolidating`:

- L3-1 goes into PLAN-09 deliverable 2, because the merged documentation makes a false statement and PLAN-09 rewrites the same class.
- The route re-check validates the decoded path as if it were the wire form: already QR-047 in PLAN-09, no new work.
- Everything else stays in the table above.
