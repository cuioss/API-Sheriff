# Landing Analysis: PLAN-02 — Routing, static assets and forward policy

epic: quality-report-2026-12
workstream: WS-01
pr: #764 (`caa0afa0`, 74 files) and #769 (`b07134ba`, 1 file), both merged through the merge queue

> Landing record for one shipped plan, written by the `analyze` verb on 2027-01-01 after checking the inbox
> message `rb-02-routing-assets-forwarding-001.md` against the merged code at `748f7a59`, the pull requests and CI.

## Deliverable Fidelity vs Spec

| Deliverable (spec) | Verdict | Evidence |
|--------------------|---------|----------|
| 1. Static assets and path confinement | shipped-as-specified, one test gap | `AssetResponseEnvelope`, `StorageDirectiveHeaders`, `UpstreamAssetSource` (one deadline since #769), `PathConfinement`. The wiring of the shared counter (QR-097) has no test (L2-1) |
| 2. Terminal dispatch, relay end of stream, error mapping | shipped-as-specified | `ResponseEnds.abortTruncatedResponse`, `ResponseStage` (`Vary` merged), `no-store` on refusals |
| 3. Forward policy, identity headers, documentation | shipped-as-specified, one new mismatch | `ForwardPolicyStage`, `ConnectionHeaders`. QR-053 brought L3-1 |
| 4. Residue of the PLAN-01 landing | shipped-modified | (a), (b), (d), (e), (f) fixed. (c) QR-043 is documented and pinned by a test, not fixed (disclosed) |

Findings: 13 fixed; QR-184 fixed in documents; QR-241 a placeholder of the report without a claim; QR-043 open.

## Three-Layer Analysis

Read by one read-only agent: by reading, no build, no test run, no write. The orchestrator re-read L1-1, L2-1, L2-2,
L3-1, L3-2, L3-3 and the code of the relay close at the file and line given. L2-3, L2-4 and the two "sound" points on
`closeBoth` and the dialer slot are recorded from the agent's reading and not re-read.

- **Dispatch:** one read-only leaf — reason: 75 files across the request path, its tests and documents
- **Verdict:** layer 1 findings (1 minor, 1 info); layer 2 findings (3 minor, 1 info); layer 3 findings (1 minor, 1 info, 1 not shown by reading). No blocker, no major.

### Layer 1 — Specified

| Finding | Claim | Verdict | Polarity | Evidence (file:line) |
|---------|-------|---------|----------|----------------------|
| L1-1 (minor) | Deliverable 4(c) allows a documented correction, its Done-when asks that the point is shown or fixed | checked | refutes | spec § Deliverables 4 |
| L1-2 (info) | "Each finding still reproduces" held for all but QR-241, which names no defect | checked | refutes | landing message § Deliverables |

**Layer 1 verdict:** findings — 2

### Layer 2 — Implemented

| Deliverable | Code trace | Test that can fail | Unexplained file / unborne claim | Verdict |
|-------------|------------|--------------------|---------------------------------|---------|
| 1 | `edge/GatewayEdgeRoute.java:474,590`, `asset/` | `UpstreamAssetBodyDeadlineTest`, `AssetEnvelopeStorageDirectivesTest`, `PathConfinementTest` | L2-1, L2-2 | checked |
| 2 | `edge/terminal/TerminalDispatch.java`, `edge/relay/ResponseStage.java:306-320` | `GatewayEdgeAnswerIntegrityTest`, `ResponseStageVaryTest` | L2-3 | checked |
| 3 | `forward/ForwardPolicyStage.java`, `http/ConnectionHeaders.java` | `ForwardPolicyClientHeaderIntegrityTest`, `ConnectionHeadersTest` | none | checked |
| 4 | `edge/relay/ConnectionReads.java`, `WebSocketRelayStage.java`, `EgressClients.java:342-347` | `WebSocketRelayContractTest`, `EgressClientsTest.java:435` | none | checked |

- L2-1 (minor, disclosed): `DirectoryAssetSourceTest.java:143-150` injects its own counter; no test notices when the edge route passes another one.
- L2-2 (minor, lane misstatement): the message calls QR-097 "asset fetches not counted against one bound". The finding is that rejected asset paths are counted on a private counter; the code fixes that.
- L2-3 (info): the truncation tests do not assert that the permit returns, the stalled-body test not that the origin connection closes.
- L2-4 (minor, lane misstatement): "all four are met as written" does not hold for 4(c), and plain `verify` was not run (the lane says so).

Javadoc-only changes no deliverable names: `ConfigLogMessages`, `RateLimitConfig`, `LimitRules`, `AssetConfig` (the third cause of a `429`).
**Layer 2 verdict:** findings — 4

### Layer 3 — Correct

| Defect | File:line | Triggering input | Effect | Severity |
|--------|-----------|------------------|--------|----------|
| L3-1 | `pipeline/RouteSelectionStage.java:67`, `forward/ForwardPolicyStage.java:200,442-451` and its Javadoc (:89-93), `doc/configuration/routing-and-forwarding.adoc:369-374` | a client sends a header of a route's `match.headers` on two lines | The route is chosen on the first line, the upstream receives both, joined. Before #764 only the first line crossed, so the plan brought this in. Javadoc and page name four headers as the only ones the gateway judges on one line; a matched header is a fifth case | minor, false claim |
| L3-2 | `http/ConnectionHeaders.java:100-101` | — | The Javadoc list of method-override names omits `x-original-method`, which the set holds (:128) | info |
| L3-3 | `edge/upstream/EgressClients.java:342-347` | callers cancel calls one after the other | QR-043: the resets reach one HTTP/2 connection. Stated truthfully in the Javadoc and the threat model (:1625-1628); no operator page says it | open finding |

Read and found sound: the truncation abort on HTTP/1 and HTTP/2; a `Connection` nomination cannot strip a gateway
header; `no-store` on refusals; the confinement of hidden paths; the single asset deadline.

**Layer 3 not shown by reading:** whether Vert.x resumes a paused leg by itself in the ping case of
`holdClosingConnection` (`WebSocketRelayStage.java`); the byte figures and "49 tests, 37 failed" of the message.

**Layer 3 verdict:** findings — 2, and QR-043 open

### Conformance to the Project's Own Rules

| Rule source | Rule | Verdict | Evidence |
|-------------|------|---------|----------|
| AGENTS.md § Before Every Commit | quality gate and plain `verify` | deviates | plain `verify` not run (message, Done when 3) |
| AGENTS.md § Testing, Dependencies | JUnit 5, no Mockito, no new dependency | conforms | diff |
| spec | a test per behaviour fix | deviates | L2-1 |
| spec | Sonar zero | not_shown_by_reading | see Routing below |

## Minors kept here (no deliverable)

| Finding | Severity | File:line |
|---------|----------|-----------|
| L2-1 wiring of the shared counter untested (PLAN-09 deliverable 2 rebuilds that wiring and is told) | minor | `edge/GatewayEdgeRoute.java:474` |
| L2-3 truncation and stall tests assert less than the release | info | `GatewayEdgeAnswerIntegrityTest`, `UpstreamAssetBodyDeadlineTest` |
| L3-2 Javadoc list incomplete | info | `http/ConnectionHeaders.java:100-101` |
| Lane residue: memory held by a relay closed while held back is not measured | minor | `WebSocketRelayContractTest` |
| Lane residue: cloud principal headers are not in the identity class (documented) | info | `http/ConnectionHeaders.java:115-128` |

## Metrics and Anomalies

- Tokens: `unknown` (the one missing required fact of the message).
- Anomalies: the build of `main` at `caa0afa0` failed on Java 27 (`UpstreamAssetBodyDeadlineTest`, two timers of one
  length on one exchange); #769 fixed it. The kernel's memory killer ended two gate runs, then `--no-parallel`. Each
  gate run rewrote 169 foreign files. #769 was made with an executor skew of 14 against an allowance of 10.

## Routing and Merge Behavior

- Review: re-read with `review-gate` after 2027-01-01T21:36Z: unresolved threads 0 and 0, body findings 4 and 0, as the
  message says. Handled 4: **not re-verified**. No reviewer saw `b96f724b`, the merge `8162d237` (five conflicts by
  hand) and `93379563` (the message).
- CI/merge: `caa0afa0` red (above), `b07134ba` green, snapshot deployment included.
- Halt-answer provenance: none.
- Sonar: the message says 0 and 0. The re-read answers `undecidable` (`head_revision_unavailable`) for both; the
  analyses it names are of `8162d237` and `93379563`. Recorded as unknown at re-read.
- Collision with PLAN-08 (ran beside it): `doc/security-threat-model.adoc` and ADR-0077, resolved by hand in the merge.

## Reconciliation Actions

- [x] row `status` → `shipped`
- [x] row `pr` stamped — 764
- [x] row `landing` stamped — `landings/PLAN-02.md`
- [x] row `plan_marshall_plan_id` stamped — `02-routing-assets-forwarding`
- [x] epic.md narrative reconciled
- [x] resume anchor updated, `queue-view.md` regenerated

## Follow-Ups

Routing under the plan profile `consolidating`:

- L3-1 is a false claim with a defect behind it: PLAN-09 deliverable 4 (same workstream, same class).
- QR-043: an operator question of this epic (handle-open).
- `DispatchStageTest$BodyDeadlineBehindASlowConnection.connectionWaitIsNotCountedAgainstTheIdleTimeout` failed twice
  under load: a watch in `epic.md`.
