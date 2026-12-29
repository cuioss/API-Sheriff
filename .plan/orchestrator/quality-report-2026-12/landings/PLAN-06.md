# Landing Analysis: PLAN-06 — Management plane, metrics, image and build wiring

epic: quality-report-2026-12
workstream: WS-04
pr: #763 (merged through the merge queue as `3c7a194d`, final head `29ed5c3a`)

> Landing record for one shipped plan, written by the `analyze` verb on 2026-12-29 after checking the inbox
> message `rb-06-management-plane-and-build-wiring-001.md` against the merged code, the pull request, CI and Sonar.

## Deliverable Fidelity vs Spec

| Deliverable (spec) | Verdict | Evidence |
|--------------------|---------|----------|
| 1. Management port, metrics labels, readiness (QR-010, QR-027, QR-067, QR-068, NEW-A-01, QR-083, QR-210, QR-214, QR-247) | shipped-as-specified, two statements left untrue | `application.properties:226` (binder off), `edge/GatewayEdgeRoute.java:633-649` (refusals counted once), `edge/admission/EdgeAdmission.java:234-274` (WARN ApiSheriff-156, one per reason and window), `Dockerfile.native` (`USER 65532:65532`); tests `ManagementMetricsRequestLabelTest`, `ShippedApplicationPropertiesTest`, `ContainerRecipeContractTest`, `GatewayEdgeRouteTest`, `EdgeAdmissionTest`. L3-1, L3-5 |
| 2. Native image, build parent, compose sample (QR-046, QR-084, QR-213) | shipped-modified | QR-046 is a warning and a contract test, the publish wiring is deferred to the operator (disclosed). QR-084: enforcer rule in `deployment/pom.xml`, tested as text only (L2-2). QR-213: one stale statement left (L3-7) |
| 3. Shutdown order and architecture tests (QR-056, QR-124) | shipped-as-specified | `GatewayEdgeRoute.java:611` (drain at priority 1000), `tls/TlsEdgeProducer.java:356` (close at 3000); `ShutdownObserverOrderContractTest` reads the annotations only (L2-1). QR-124: three of four tests gained checks (L2-4) |
| 4. CI workflows (QR-211, QR-212, QR-248) | shipped-modified | QR-211 not reproducible, confirmed at `.github/workflows/benchmark.yml:216-224`. QR-212 adds path triggers only. QR-248 in part; the rest is deferred to the operator (disclosed) |

All 17 finding ids are accounted for in the message: 14 fixed, QR-211 not reproducible, QR-046 and QR-248 fixed in part
with the remainder deferred to the operator.

## Three-Layer Analysis

Read by one read-only agent: by reading, no build, no test run, no write. The orchestrator re-read L1-1, L2-1, L2-2,
L2-4, L3-1 (the comment, not the Quarkus bytecode), L3-2, L3-4, L3-5, L3-6, L3-7, L3-8 and the two "confirms" rows on
the refusal counting and the limiter at the file and line given. L2-3, L2-5, L2-6, L3-3, L3-9 and L3-10 are recorded
from the agent's reading and not re-read.

- **Dispatch:** one read-only leaf — reason: 45 files across code, build files, workflows and documents
- **Verdict:** layer 1 findings (2 info); layer 2 findings (3 minor, 3 info); layer 3 findings (4 minor, 6 info)

### Layer 1 — Specified

| Finding | Claim | Verdict | Polarity | Evidence (file:line) |
|---------|-------|---------|----------|----------------------|
| L1-1 | Hypothesis "each finding still reproduces": 16 of 17 did; QR-211 did not (the token step was moved by #756, `00d6960d`) | checked | refutes | `.github/workflows/benchmark.yml:216-224` |
| L1-2 | "Done when" asks that every LOW and INFO finding is corrected and also allows "deferred (reason and owner)", used for part of QR-248; a positive and a negative test per behaviour fix has no practical form for QR-212 and `claude.yml` | checked | refutes | spec § Done when |
| L1-3 | Hypothesis "the recorded recommendation is the right fix" | not_shown_by_reading | none | — |

The hypothesis of L1-1 is stamped `contradicted`, re-scoped, on the spec. **Layer 1 verdict:** findings — 2

### Layer 2 — Implemented

| Deliverable | Code trace | Test that can fail | Unexplained file / unborne claim | Verdict |
|-------------|------------|--------------------|----------------------------------|---------|
| 1 | binder key, `GatewayEdgeRoute.java:633-649`, `EdgeAdmission.java:234-274`, digest pin, resource includes, `USER 65532:65532` | `ManagementMetricsRequestLabelTest`, `ShippedApplicationPropertiesTest`, `ContainerRecipeContractTest`, `GatewayEdgeRouteTest`, `EdgeAdmissionTest` | L2-3, L2-5, L2-6 | checked |
| 2 | guide warning, enforcer rule, comments | `BuildParentContractTest`, `ComposeSampleVariantGuardWiringTest` (both read files as text) | L2-2 | checked |
| 3 | observer priorities, three architecture tests | `ShutdownObserverOrderContractTest` (annotations), new controls in three architecture tests | L2-1, L2-4 | checked |
| 4 | `config-validation.yml` paths, `claude.yml` gate and concurrency | none | L2-3 | checked |

- L2-1 (minor): QR-056 is tested by reflection on the `@Priority` values (`ShutdownObserverOrderContractTest.java:57-73`). It fails at the base, but nothing shows that the listener stays open while the drain waits. Disclosed by the lane.
- L2-2 (minor): QR-084 is tested by a pattern over `deployment/pom.xml` read as text (`ComposeSampleVariantGuardWiringTest.java:81-119`). The refusal itself rests on three manual runs. Disclosed by the lane.
- L2-3 (info): no automated test for the builder step of `release.yml`, the change of `check-image-pins.py`, the paths of `config-validation.yml` (QR-212) or the gate of `claude.yml` (QR-248).
- L2-4 (minor, lane misstatement): "four architecture tests tightened" holds for three. The diff of `LoopbackEphemeralBindArchTest.java` adds Javadoc only (it states the rule's limits, which is what QR-124 asked for).
- L2-5 (info): the table of the pull request names `EdgeAdmissionTest` as failing at the base with "counted 0.0"; at the base that class cannot compile, so the message can only come from `GatewayEdgeRouteTest`.
- L2-6 (info): `release.yml:769` now binds the smoke container to `127.0.0.1:19000`; neither the message nor the pull request names this hunk.

No file of the diff is unexplained. **Layer 2 verdict:** findings — 6

### Layer 3 — Correct

| Defect | File:line | Triggering input | Effect | Severity |
|--------|-----------|------------------|--------|----------|
| L3-1 | `api-sheriff/src/main/resources/application.properties:217-226` | the binder switched off | The comment says "nothing is lost". By the agent's reading of the Quarkus classes the key also removes the connection, active-request and byte meters of the HTTP server; no `sheriff_*` meter replaces them. Nothing in the tree relies on them. Not confirmed by a run | minor |
| L3-2 | `tls/TlsEdgeProducer.java:356-362`, `edge/admission/EdgeAdmission.java:452-463` | `SIGTERM` while an opaque `passthrough_sni` relay is open | The drain counts admitted, terminated requests only, so it returns without waiting for the relay and `listener.stop()` cuts it. QR-056 itself (terminated requests that arrive through the front listener) is fixed; `doc/user/edge-security.adoc:862-867` does not say that opaque relays are not waited for | minor |
| L3-3 | `ManagementMetricsRequestLabelTest.java:70-88` | a `metricsName` set on an egress client | The `http.client` meters are not switched off; they are inactive only because no client names one. The test starts no upstream and would not notice | info |
| L3-4 | `edge/admission/EdgeAdmission.java:235-237` | a drain while the cap is full | The refusal is logged and labelled `cap`, not `draining`, because the permit is tried first | info |
| L3-5 | `doc/security-threat-model.adoc:2549-2550` | — | GW-10 cites `ContainerRecipeContractTest` for "the image recipes and the compose sample". The test reads `README.adoc` and `doc/**/*.adoc` only (`ContainerRecipeContractTest.java:210-215`), so an unbound port in the compose sample turns no test red | minor, false claim |
| L3-6 | `.github/workflows/claude.yml:28-35` | a maintainer assigns or labels an outsider's issue that mentions the trigger | The gate reads the association of the author of the text, so the job is skipped where it started before. No bypass found | minor |
| L3-7 | `integration-tests/docker-compose.yml:595,682,772,857,1050,1466` | — | Six comments still say the HTTPS management ports are 19000-19004 and 19006-19009; 19010 and 19011 are HTTPS too. QR-213 is therefore fixed in part | info, false claim |
| L3-8 | `doc/development/integration-test-topology.adoc:1363-1365` | — | A third text says a later JWKS failure never takes readiness `DOWN` and omits `jwks.max_staleness_seconds` (QR-210 named two) | info |
| L3-9 | `.claude/skills/release/check-image-pins.py:69` | an indented or `%prod.`-prefixed builder declaration | Skipped silently by the script; neither exists today | info |
| L3-10 | `build-parent/pom.xml:135-149` | — | The premise of QR-046 holds: the grandparent binds the central-publishing plugin and nothing here skips it | info (confirms) |

Read and found sound: each refusal before admission is counted once and the status is set before it is recorded
(`GatewayEdgeRoute.java:633-649`); the WARN limiter is safe under concurrency and carries nothing of the request
(`EdgeAdmission.java:261-274`); ApiSheriff-156 is in the WARN range, uses `%s` and is documented; the observer order by
annotation is drain 1000, default 2500, close 3000.

**Layer 3 not shown by reading:** whether Quarkus or an extension closes something the drain needs between the two
observers; whether members of the organization arrive as `MEMBER` in `claude.yml`; that `65532:65532` is `nonroot` in
the base image, that the native build works with the pinned builder and the narrowed resource includes, and that the
enforcer rule refuses in `validate`; whether the tests pass.

**Layer 3 verdict:** findings — 9 (L3-10 confirms)

### Conformance to the Project's Own Rules

| Rule source | Rule | Verdict | Evidence |
|-------------|------|---------|----------|
| CLAUDE.md § Logging | LogRecord, `%s`, id range, documented | conforms | `ADMISSION_REFUSED` 156 and its row in `doc/LogMessages.adoc` |
| CLAUDE.md § Security | never log sensitive data | conforms | token, description and window only |
| CLAUDE.md § Testing, Pre-1.0 | JUnit 5, no Mockito or Hamcrest, no deprecation | conforms | diff |
| CLAUDE.md § Javadoc | public types and members documented | conforms | `Refusal`, the two priority constants |
| spec | fail closed; no new dependency | conforms | enforcer rule and release step refuse; POM changes are comments and one execution |
| spec | changed behaviour updates its page and the matching threat-model entry | deviates | pages updated; only GW-10 changed, no edit to the admission and drain entries for QR-067 and QR-056 (minor) |
| spec | a positive and a negative test per behaviour fix | deviates | L2-1, L2-2, L2-3 |
| spec | `verify -Ppre-commit`, `verify`, Sonar zero | not_shown_by_reading | see Metrics and Routing below |

## Minors kept here (no deliverable)

| Finding | Severity | File:line |
|---------|----------|-----------|
| L2-1 QR-056 tested on annotations only | minor | `ShutdownObserverOrderContractTest.java:57-73` |
| L2-2 QR-084 tested as text only | minor | `ComposeSampleVariantGuardWiringTest.java:81-119` |
| L2-3 no test for four workflow and script changes | info | `.github/workflows/release.yml:427-446` |
| L2-4 lane misstatement on the fourth architecture test | minor | `LoopbackEphemeralBindArchTest.java:91-98` |
| L3-2 opaque passthrough relays are not waited for on shutdown | minor | `tls/TlsEdgeProducer.java:356-362` |
| L3-3 `http.client` meters inactive by default only | info | `ManagementMetricsRequestLabelTest.java:70-88` |
| L3-4 refusal labelled `cap` while draining | info | `edge/admission/EdgeAdmission.java:235-237` |
| L3-6 `claude.yml` no longer starts on a maintainer's act on an outsider's text | minor | `.github/workflows/claude.yml:28-35` |
| L3-9 `check-image-pins.py` skips an indented declaration | info | `.claude/skills/release/check-image-pins.py:69` |
| L1-2 "Done when" clauses not satisfiable as written for QR-212, QR-248 | info | spec |
| Lane residue: integration-test stack publishes its management ports on every interface | info | `integration-tests/docker-compose.yml` |
| Lane residue: older instance counts | info | `BodyLimitActivationWiringTest.java:53`, ADR-0075:160 |
| Lane residue: an established WebSocket relay is not counted on `sheriff_requests_total` | info | `edge/relay/WebSocketRelayStage.java`, `edge/terminal/TerminalDispatch.java` |
| Lane residue: `check-image-pins.py` reports 17 other stale pins (release step 0) | info | `.claude/skills/release/` |

## Metrics and Anomalies

- Tokens: `unknown` (the harness measured none; the one missing required fact of the message).
- Duration: not recorded.
- Anomalies: the first quality-gate run was killed by the kernel for lack of memory while other sessions built; the
  lane then built with `--no-parallel --timeout 1800`. It started the next gate run on the tree the killed run had
  left and attributed the churn afterwards (its own report). Every gate run rewrote about 138 files the branch did not
  write. Skills `java-core`, `java-security` and `cui-testing` were not loaded as separate calls. Executor 0.1.2351,
  lane 0.1.2358.

## Routing and Merge Behavior

- Review: CodeRabbit reviewed `50c79c91` and `0c49b254`; the final head `29ed5c3a` (two test classes) passed its
  check and has no written review. Re-read on 2026-12-29T16:40Z with `review-gate`: `unresolved_review_threads` 0
  (same), `review_body_findings_total` 1 (same). `review_body_findings_handled` 1 is **not re-verified**: the gate
  holds no disposition after the run and the progress file carries no `finding:` line. One thread declined with a
  reason (derive the enforcer's values in Maven). Sourcery did not review.
- CI/merge: merge queue, `3c7a194d`. The five workflow runs of the merge commit on `main` are green (Maven Build,
  Integration Tests, Demo Client E2E, Config Validation, Scorecard).
- Halt-answer provenance: none.
- Sonar: the message says 0 issues, 0 hotspots, gate OK, new-code coverage 97.9 %. The re-read after the merge
  answers `undecidable` (`head_revision_unavailable`); the analysis it names is of `29ed5c3a`, the final head.
  Recorded as unknown at re-read, not as a difference.
- Release: the pull request does not touch `.github/project.yml`.
- Collision with PLAN-02 (runs beside it): none reported; PLAN-02 is still open.

## Reconciliation Actions

- [x] row `status` → `shipped`
- [x] row `pr` stamped — 763
- [x] row `landing` stamped — `landings/PLAN-06.md`
- [x] row `plan_marshall_plan_id` stamped — `06-management-plane-and-build-wiring`
- [x] epic.md narrative reconciled (queue annotations, decision, open defect for `total_tokens`, watches)
- [x] PLAN-07 extended by deliverable 5 (the untrue statements)
- [x] resume anchor updated
- [x] `queue-view.md` regenerated

## Follow-Ups

Routing under the plan profile `consolidating` (`standards/plan-profiles/consolidating.md`): a false claim becomes a
deliverable and joins the open staged plan of its surface; minors and infos stay in this record; a lane's
misstatement is stated once here.

- The untrue statements (L3-5 GW-10 test attribution, L3-1 "nothing is lost", L3-7 QR-213 remainder, L3-8 QR-210
  remainder): appended to PLAN-07 as deliverable 5. PLAN-07 already owns the test corpus, the integration-test compose
  file and the topology page; PLAN-08 is at the cap of six deliverables.
- Deferred by the lane to the operator: the publish wiring behind QR-046 (a release setting), and for QR-248 a
  concurrency group for `release.yml`, `egress-policy: block`, the `allowed_tools` of `claude.yml` and anything in
  `.github/project.yml`. These are operator questions of this epic.
- Everything else: the table above.
