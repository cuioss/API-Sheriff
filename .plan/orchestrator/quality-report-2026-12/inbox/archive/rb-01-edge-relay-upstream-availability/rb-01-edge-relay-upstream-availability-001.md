envelope_version=1
sender_type=plan
sender_id=rb-01-edge-relay-upstream-availability
epic=quality-report-2026-12
kind=landing
created=2026-12-29T02:33:22Z

```landing-facts
schema=landing-facts/1
plan_id=rb-01-edge-relay-upstream-availability
epic=quality-report-2026-12
pr=#761
merge_state=merged
cleanup_owed=false
deliverables_total=4
deliverables_done=4
total_tokens=unknown
harness=claude
model=claude-fable-5-2
effort=not-named
plugin_version=0.1.2351
steps=setup:done,implement:done,build-gate:done,self-review:clear,pr:done,reviews:done,merge:done
unresolved_review_threads=0
review_body_findings_total=6
review_body_findings_handled=6
sonar_open_new_issues=0
```

# Landing — PLAN-01 edge relay and upstream availability

Pull request #761, merged through the merge queue as `d55b4f9d`. Final head of the branch: `de273cfc`.
Executor 0.1.2351, lane 0.1.2358 (distance 7 in the last number, allowed). The spec copy of the call and the
ledger copy differ in one line (`Depends on: PLAN-10`); PLAN-10 landed as #758 and is in the base.

## Deliverables

All four are met. Every finding id:

| Deliverable | Commit | Findings fixed |
|---|---|---|
| D1 WebSocket and HTTP relay | `d3262e3b` | QR-006, QR-009, QR-044, QR-045, QR-054, QR-055, QR-060, QR-066, QR-103, QR-207 |
| D2 upstream egress clients | `578a8c40` | QR-007, QR-008, QR-019, QR-020, QR-043, QR-122, QR-123, QR-206, QR-208 |
| D3 admission, edge route, listener limits | `55c53e53`, `d043a53c` | QR-013, QR-029, QR-091, QR-092, QR-108, QR-156, QR-158, QR-209, QR-234 |
| D4 source detection and documents | `7c48ff29` | QR-090, QR-157, QR-231, QR-232, QR-233 |

- **QR-018: not reproducible at head.** Fixed on `main` by `20b0c16d` (#732) after the report's commit:
  `edge/relay/UpgradedConnectionClose.java`, called from `WebSocketRelayStage`, pinned by
  `UpgradedConnectionCloseTest:98`.
- No finding is deferred.
- Later commits: `4e7df09e` (documents), `e1113f1d` (first Sonar read, gate formatting), `1ae604e7`, `63d7edeb`,
  `de273cfc` (review fixes), `3f62014b` (merge of `main`, #760).

Done-when evidence:

- Regression tests with a positive and a negative case for every HIGH/MEDIUM finding: the tables of the pull
  request body name them per finding.
- `verify -Ppre-commit` at `3f62014b`: success, 10,124 tests; it rewrote 452 files, none of this branch, all
  reverted. `verify` at `de273cfc`: success, 10,124 tests, nothing rewritten.
- Sonar at `de273cfc`: 0 open issues, 0 hotspots, quality gate OK, coverage of new code 91.8 %.
- Checks of #761 green at `de273cfc`.

## Hypotheses

- QR-018 refuted at head (above).
- QR-157 premise confirmed: the source key is the TCP peer (`SourceKeys`), so a front that passes SNI through
  makes all clients one source; the documents now say so.
- `pause()` on a Vert.x WebSocket does not stop the automatic pong (run, not read): the relay stops reading the
  channel that is not writable instead.
- A pool wait for an upstream connection can no longer be staged at the edge once the pool equals the admission
  cap (run): two edge tests were replaced by one at the dispatch.

## Findings

- The security review before the pull request found that the `429` of a blocked source and the `503` of a
  refused admission were answered ahead of the framing gate on a kept connection. Fixed in `d043a53c`: every
  answer written before the gate judged the request retires its HTTP/1.x connection.
- First Sonar read: five findings in test code (`java:S2925` ×3, `java:S1612` ×2), fixed in `e1113f1d`.
- CodeRabbit: two reviews, six threads and six body findings, all minor, all fixed and answered. The review
  gate reports 6 body findings, the same as my count.

## Decisions taken without asking

- QR-234: per-request admission state moved into a holder object instead of context-map keys.
- A failed WebSocket dial releases its admission itself.
- Upstream handshake timeout answered `504`; connect and handshake bound are both 10 s.
- Pool sizing: HTTP/1.x pool and wait queue (never below 16) from `admission_cap`, WebSocket dialer from
  `websocket_relay_cap`; HTTP/2: 100 streams, 65,535-byte stream window, connection window twice their sum.
- The read-stall bound of a relayed response is fixed at 30 s, without a configuration key.
- QR-208: `UPSTREAM_CIRCUIT_OPEN` counts refusals only; the opening of a circuit is logged, not counted.
- The framing gate runs first; a repeated `Host` field is refused; an unknown method is reported and retires
  its connection; the message for a stripped `Connection` token does not echo the client's spelling.
- The level of a source stops at two thresholds.
- QR-108 is limited to the test the finding cites.
- Backpressure stops reading only the channel that is backed up, not both legs.
- Internal Vert.x and netty types are used where the public API offers no handle (channel auto-read, immediate
  close).
- Two HTTP/2 cases of `GatewayEdgeRequestBodyIdleTimeoutTest` removed and replaced by
  `DispatchStageTest.BodyDeadlineBehindASlowConnection`.
- Red checks (test fails without the fix) were run with a local JUnit launcher, not through the build queue.
- I edited and committed while a build of mine was still queued, three times, each time before it started, so
  that its result belonged to the new head.
- I pushed before the local gate result was in, and ran the gate beside the checks.
- One quality-gate run was killed by the kernel's out-of-memory killer while two other builds ran; I ran the
  retry and the final `verify` with `--no-parallel`, which the runbook names for native-image builds only.
- CodeRabbit is `review_complete_after_handling`: its last full review covers up to `3f62014b`. **No full
  review saw `de273cfc`** (two documents); the reviewer verified its ADR change in the thread.
- Sourcery declined the pull request for its size (3,745 lines); it is optional.
- CodeRabbit was rate-limited when the pull request opened; the review was triggered after the window.

## Questions asked

None.

## Residue

Left for a follow-up, most of it named in `doc/security-threat-model.adoc`:

- A single malformed `Host` field (comma-joined or empty) passes the gate; the Javadoc of `EdgeRequests` on
  authority parsing is unchanged.
- The `405` of an unknown method carries no security headers (as before this change).
- A WebSocket dial is not cancelled when the client leaves; the close of a relay waits for the flush of a peer
  that does not read; such a peer keeps its connection until the idle timeout.
- An admitted WebSocket dial can wait for a dialer connection that is still closing, for the handshake bound at
  most (stated in the Javadoc; the permit is not tied to the release of the dialer slot).
- A gRPC client that keeps sending and reads nothing keeps its call; only the stream idle timeout applies.
- The 30 s read-stall bound is fixed, unmetered and logged at debug level only.
- `Sec-WebSocket-Protocol` is outside the forward policy.
- An upstream's HTTP/1.x pool can hold `admission_cap` connections.
- A refused request closes its HTTP/1.x connection, so a pooling front proxy reconnects under load.
- An HTTP/2 client whose TCP connection takes nothing holds its reset until the idle timeout.
- Untested: retirement after a stage-0 failure and after the executor-rejection `503`; the admission of a `405`
  into the threat feed; the guard that skips backpressure on a closed leg.
- The reserved-body `413` is not in the documented list of answers ahead of the gate.
- A dial failure after the bound is reported as `504`; the static map of open request bodies is unchanged.
- QR-233: ADR-0077 and the package-info of `edge/admission` were not changed; QR-108:
  `GatewayEdgeHeldAnswerBudgetTest` was not changed.
- The controls of QR-007, QR-044 and QR-045 are tests that existed before.
- `doc/user/protocol-routes.adoc` still mentions "vertx-core 4.5.34"; some AsciiDoc list warnings remain.
- The quality gate rewrites about 452 files that no branch touches on every run (known churn).
