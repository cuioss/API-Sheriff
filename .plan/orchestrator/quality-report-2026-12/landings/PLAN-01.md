# Landing Analysis: PLAN-01 — Edge relay and upstream availability

epic: quality-report-2026-12
workstream: WS-01
pr: #761 (merged through the merge queue as `d55b4f9d`, final head `de273cfc`)

> Landing record for one shipped plan, written by the `analyze` verb on 2026-12-29 after checking the inbox
> message `rb-01-edge-relay-upstream-availability-001.md` against the merged code, the pull request, CI and Sonar.

## Deliverable Fidelity vs Spec

| Deliverable (spec) | Verdict | Evidence |
|--------------------|---------|----------|
| 1. WebSocket and HTTP relay | shipped-modified | `edge/relay/WebSocketRelayStage.java:342-376,740-776,809-817,835-893`; `edge/relay/ResponseStage.java:264-285`; tests `WebSocketRelayContractTest`, `ResponseStageStalledClientTest`, `TerminalDispatchStalledClientTest`. The backpressure of QR-006 and QR-060 is in doubt (L3-1, L3-2) |
| 2. Upstream egress clients | shipped-modified | `edge/upstream/EgressClients.java:232-240,265-277,343-345`; `DispatchStage.java:1910`; `UpstreamFailureMapper.java:151`. QR-043 is not fixed (L2-1) |
| 3. Admission, edge route, listener limits | shipped-as-specified, QR-108 in part | `edge/admission/EdgeAdmission.java:266,334`; `edge/GatewayEdgeRoute.java:731-750`; `FramingGate.java:128`; tests `EdgeAdmissionTest.WebSocketRelaySubBudget`, `GatewayEdgeFramingCorpusTest`, `FramingGateTest`. QR-108: one of three cited test files (L2-3) |
| 4. Source detection and documents | shipped-as-specified, QR-233 in part | `detection/SourceLedger.java:273`; `SourceLedgerTest`, `SourceKeyResolverTest`. QR-233: ADR-0077 and the package-info untouched (L2-2) |

Of 34 findings: QR-018 was not reproducible (fixed before the plan by `20b0c16d`, #732). **QR-043 is not fixed.
QR-108 and QR-233 are fixed in part.** The message's "No finding is deferred" is wrong for these three; its own
Residue section names two of them. The remainder is appended to PLAN-02 as deliverable 4.

## Three-Layer Analysis

Read by one read-only agent: by reading, no build, no test run, no write. Library behaviour was read from the
bytecode of vertx-core 5.2.3. The orchestrator re-read L3-1, L3-2, L2-1 and L3-4 at the file and line given
(`WebSocketRelayStage.java:835-893,950-968`, `EgressClients.java:262-277,322-345`). The other rows are recorded
from the agent's reading.

- **Dispatch:** one read-only leaf — reason: 53 files of relay, pool and admission code on the availability boundary
- **Verdict:** layer 1 findings (1 info); layer 2 findings (1 major, 2 minor, 1 info); layer 3 findings (1 blocker, 1 major, 2 minor, 1 info), 2 points not shown by reading

### Layer 1 — Specified

| Finding | Claim | Verdict | Polarity | Evidence (file:line) |
|---------|-------|---------|----------|----------------------|
| L1-1 | QR-018 "every WebSocket session leaks a connection slot" did not hold at the base: `20b0c16d` (#732) is an ancestor | checked | refutes | `edge/relay/UpgradedConnectionClose.java:73-86`, `UpgradedConnectionCloseTest:99` |
| L1-2 | The finding counts of the spec are consistent (34 = 8 + 8 + 14 + 4) | checked | confirms | spec |
| L1-3 | "A regression test fails at `f77c0834`" | not_shown_by_reading | none | needs a run |

Stamped on the spec: claim 5 (QR-018) and claim 10 (every finding reproduces) `contradicted`, absorbed.
**Layer 1 verdict:** findings — 1 (info)

### Layer 2 — Implemented

| Deliverable | Code trace | Test that can fail | Unexplained file / unborne claim | Verdict |
|-------------|------------|--------------------|----------------------------------|---------|
| 1 | `WebSocketRelayStage.java:835-893` | `WebSocketRelayContractTest` (first hold only) | L2-4 | checked |
| 2 | `EgressClients.java:343-345` | `EgressClientsTest.ClientsAsBuilt`, `UpstreamRequestResetTest` | L2-1 | checked |
| 3 | `EdgeAdmission.java:266,334`, `GatewayEdgeRoute.java:731-750` | `EdgeAdmissionTest`, `GatewayEdgeFramingCorpusTest` | L2-3 | checked |
| 4 | `SourceLedger.java:273` | `SourceLedgerTest`, `SourceKeyResolverTest` | L2-2 | checked |

- L2-1 (major, false claim): QR-043 is listed as fixed. Streams go to a further HTTP/2 connection only past 100
  concurrent streams (`EgressClients.java:343`, `HTTP2_STREAMS_PER_CONNECTION`). A caller that opens and cancels in
  sequence stays on one connection, so the resets still reach the upstream's reset-flood guard together. The one
  test (`streamsPastTheBoundUseAFurtherConnection`) covers 101 streams. The Javadoc at `EgressClients.java:332`
  claims the spread.
- L2-2 (minor, false claim): QR-233 is listed as fixed; `doc/adr/0077-…adoc:72` and
  `edge/admission/package-info.java` are untouched. The message's Residue says so.
- L2-3 (minor, false claim): QR-108 cites three test files; only `ThreatAlertsTest` was addressed. The message
  says "limited to the test the finding cites".
- L2-4 (info): every stalled-client test uses HTTP/1.1 sockets; the HTTP/2 abort path has no such test.
- Unborne claims of the message: "backpressure stops reading only the channel that is backed up, not both legs"
  (both legs are paused, `WebSocketRelayStage.java:845-848`); "the static map of open request bodies is unchanged"
  (`OPEN_REQUEST_BODIES` is new in this diff).

No file of the diff is unexplained. **Layer 2 verdict:** findings — 4

### Layer 3 — Correct

| Defect | File:line | Triggering input | Effect | Severity |
|--------|-----------|------------------|--------|----------|
| L3-1 | `edge/relay/WebSocketRelayStage.java:878-893` | One side sends faster than the other reads, through a hold and resume cycle in which a leg is paused again with frames still queued | `resumeOnceDrained` calls `setAutoRead(true)` on both channels, also on one the relay never switched off. Vert.x switches auto-read off itself once 8 messages wait on a paused connection and does not switch it off a second time. Reading then continues into a paused connection and the pending frames grow without bound. Reopens QR-006 and QR-060. **The code and the library bytecode were read; the heap growth is inferred and not shown by a run** | blocker (candidate) |
| L3-2 | `WebSocketRelayStage.java:963-968` | A held-back relay ends (idle timeout, upstream close, session end) while a peer keeps sending and reads nothing | `closeBoth` switches reading on and never resumes the paused legs; the close of a leg whose peer does not read may never complete, while the admission permit is already returned. Contradicts `doc/security-threat-model.adoc:1466,1500`. Not shown by a run | major |
| L3-3 | `WebSocketRelayStage.java:845-848` | A half-duplex client that sends a large burst before it reads, against an upstream that pushes | Any full queue pauses both directions; the two stand still until the idle timeout. The pause of both legs is documented, this consequence is not | minor |
| L3-4 | `edge/upstream/EgressClients.java:63-66,265-277` | — | The class Javadoc says every upstream client has a bounded wait queue; the WebSocket dialer is built with no queue bound | minor |
| L3-5 | `WebSocketRelayStage.java:360-363` | a client `Sec-WebSocket-Protocol` value | Reaches the upstream whatever `headers_allow` says. Named as a residual in the threat model | info |

Read and found sound: permit accounting of relay, held and session sub-permits (`EdgeAdmission.java:266-289,334-346`),
no leak or double release; the framing gate runs before the stage-1 checks and every answer ahead of it retires its
HTTP/1.x connection (`GatewayEdgeRoute.java:617-627,701,735,749-750`).

**Layer 3 not shown by reading:** whether a WebSocket dial of a departed client queues on the capped dialer beyond
the relay budget (`EgressClients.java:265-277`); whether an HTTP/2 client with a zero stream window and a small
response leaves the end of the response unflushed with no bound (`ResponseStage.java:270-276,410-416`).

**Layer 3 verdict:** findings — 5

### Conformance to the Project's Own Rules

| Rule source | Rule | Verdict | Evidence |
|-------------|------|---------|----------|
| CLAUDE.md § Logging | CuiLogger, `%s`, LogRecord documented | conforms | template 151, `doc/LogMessages.adoc` |
| CLAUDE.md § Pre-1.0 | no `@Deprecated`, remove unused | conforms | the old context keys are removed |
| CLAUDE.md § Pre-Commit | no `@SuppressWarnings` for compiler warnings | conforms | diff |
| CLAUDE.md § Testing | no Mockito or Hamcrest; log records read from a copy | conforms | `testsupport/BreakerLog.java:44` |
| CLAUDE.md § Javadoc | public types documented, `@since` | conforms | `Admitted`, `ClientReadStalled` |
| CLAUDE.md § Security | secure defaults, nothing sensitive logged | conforms | debug lines carry route id and failure text |
| spec § Standing Constraints | a behaviour change updates its page, truthfully | deviates | threat model `:1466`, `EgressClients.java:63-66,332` |

## Minors kept here (no deliverable)

| Finding | Severity | File:line |
|---------|----------|-----------|
| L3-3 both directions pause on any full queue | minor | `WebSocketRelayStage.java:845-848` |
| L3-5 `Sec-WebSocket-Protocol` outside the forward policy | info | `WebSocketRelayStage.java:360-363` |
| L2-4 no HTTP/2 stalled-client test | info | `ResponseStageStalledClientTest` |
| Lane residue: a single malformed `Host` passes the gate | minor | `edge/request/EdgeRequests.java` |
| Lane residue: the `405` of an unknown method carries no security headers | minor | `edge/GatewayEdgeRoute.java` |
| Lane residue: a WebSocket dial is not cancelled when the client leaves | minor | `WebSocketRelayStage.java` |
| Lane residue: the 30 s read-stall bound is fixed, unmetered, logged at debug | info | `ResponseStage.java:264-285` |
| Lane residue: a refused request closes its HTTP/1.x connection | info | `GatewayEdgeRoute.java:735` |
| Lane residue: untested paths (retirement after a stage-0 failure and after the executor `503`; a `405` in the threat feed) | minor | `GatewayEdgeRoute.java` |
| Lane residue: `doc/user/protocol-routes.adoc` names "vertx-core 4.5.34" | info | `doc/user/protocol-routes.adoc` |

The two points not shown by reading are part of deliverable 4 of PLAN-02 only as far as L3-1 and L3-2 reach them.

## Metrics and Anomalies

- Tokens: `unknown` (the harness measured none; the one missing required fact of the message).
- Duration: not recorded.
- Anomalies: one quality-gate run killed by the kernel for lack of memory; pushes before the local gate result;
  red checks run with a local JUnit launcher instead of the build queue; the gate rewrites about 452 files no
  branch touches on every run.

## Routing and Merge Behavior

- Review: CodeRabbit, two reviews, six threads, six body findings. Re-read on 2026-12-29T09:00Z with `review-gate`:
  `unresolved_review_threads` 0 (same), `review_body_findings_total` 6 (same). `review_body_findings_handled` 6 is
  **not re-verified**. `de273cfc` (two documents) was seen by no full review. Sourcery declined for size.
  No review found L3-1, L3-2 or L2-1.
- CI/merge: merge queue, `d55b4f9d`. The five workflow runs of the merge commit on `main` are green.
- Halt-answer provenance: none.
- Sonar: the message says 0. The re-read after the merge answers `undecidable` (`head_revision_unavailable`); the
  analysis it names is of `de273cfc`, the final head. Recorded as unknown at re-read.
- Collision with PLAN-05 (ran beside it): the lane merged `main` once (`3f62014b`, after #760) and reports no
  conflict. The gate had predicted the shared files; no declared surface needs a correction.

## Reconciliation Actions

- [x] row `status` → `shipped`
- [x] row `pr` stamped — 761
- [x] row `landing` stamped — `landings/PLAN-01.md`
- [x] row `plan_marshall_plan_id` stamped — `01-edge-relay-upstream-availability`
- [x] epic.md narrative reconciled (queue annotation, decision, open defects)
- [x] PLAN-02 extended by deliverable 4
- [x] resume anchor updated
- [x] `queue-view.md` regenerated

## Follow-Ups

Routing under the plan profile `consolidating` (`standards/plan-profiles/consolidating.md`): a blocker, a major and
a false claim become a deliverable and join the open staged plan of the workstream; minors and infos stay here.

- L3-1, L3-2, L2-1 (QR-043), L2-2 (QR-233), L2-3 (QR-108), L3-4 and the overstated threat-model sentence: appended
  to PLAN-02 (WS-01, the next plan in the queue) as deliverable 4. The deliverable asks for a run that confirms
  L3-1 and L3-2 before the fix, since both rest on a reading.
- The operator may prefer a plan of its own for L3-1; it is reported with this landing.
