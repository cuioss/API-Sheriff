# PLAN-01: Edge, relay and upstream availability

epic: quality-report-2026-12
workstream: WS-01

> Staged plan spec — one shippable unit of work, implemented through `/land-spec` (runbook lane).
> This spec is SELF-SUFFICIENT: the emitted command is a one-line pointer and carries no brief.
> The full text, proof and recommendation of every finding named below is in
> `.plan/orchestrator/quality-report-2026-12/archive/quality-report/findings.adoc` under the heading `=== QR-NNN` (the review reports, archived in this epic).
> See `persona-plan-orchestrator/standards/orchestration-model.md` for the tier and hand-off contract.

## Objective

Close the availability and resource-accounting defects of the request edge: WebSocket and gRPC relays that leak permits, connection slots or heap, upstream clients left at undocumented Vert.x defaults, and slow-reader paths with no bound. After this plan a hostile or merely slow client can no longer take an upstream, a relay cap or the listener away from everyone else, and each bound the configuration declares is one the runtime enforces.

Findings carried: 34 (8 HIGH, 8 MEDIUM, 14 LOW, 4 INFO). This is a deliberately large plan (plan profile `consolidating`, operator decision 2026-12-25): many findings of one code area are fixed in one pull request.

## Deliverables

1. **WebSocket and HTTP relay: backpressure, permit and slot accounting.** Fix every finding listed here, highest severity first; each fix carries the regression test named in the Standing Constraints.
   - QR-006 (HIGH) — A WebSocket client that floods pings and never reads the answers grows the gateway heap until OutOfMemoryError, because Vert.x auto-pongs bypass all backpressure — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/relay/WebSocketRelayStage.java:536-567 (relayFrame), :575-580 (applyBackpressure); class Javadoc claim :79-83
   - QR-009 (HIGH) — Nothing bounds how long a client may take to read a relayed HTTP response, so slow readers hold admission permits until they read, leave, or the 60s connection idle reap — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/relay/ResponseStage.java:216-232 (pipeThenEnd); edge/terminal/TerminalDispatch.java
   - QR-044 (MEDIUM) — The upstream WebSocket handshake has no read timeout, so a TCP-accepting but silent upstream leaves the dial pending indefinitely, contrary to the class Javadoc's promised 504 — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/relay/WebSocketRelayStage.java:246-259; edge/upstream/EgressClients.java:187-194
   - QR-045 (MEDIUM) — The five-minute gRPC stream-idle bound does nothing once the upstream has finished and only the client is not reading — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/relay/ResponseStage.java:330-353; ADR-0060
   - QR-054 (MEDIUM) — The client's Sec-WebSocket-Extensions header is forwarded, so an upstream that enables compression breaks the relay at its first message — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/relay/WebSocketRelayStage.java:255 (forwardHeaders.forEach(options::addHeader)); http/ConnectionHeaders.java (REQUEST_STRIP)
   - QR-055 (MEDIUM) — A fragmented text message is corrupted when a fragment ends inside a multi-byte character — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/relay/WebSocketRelayStage.java:569-573 (dataFrame); claim :75-76
   - QR-060 (MEDIUM) — The WebSocket back-pressure and the relay of binary frames can be broken without any test failing — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/relay/WebSocketRelayStage.java:565-580; src/test/java/de/cuioss/sheriff/gateway/edge/relay/WebSocketRelayStageTest.java
   - QR-066 (MEDIUM) — WebSocket subprotocols cannot be used through the gateway — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/relay/WebSocketRelayStage.java:246-255
   - QR-103 (LOW) — When the upstream sends a close frame but leaves TCP open, the client is not told and its next frame raises an uncaught exception — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/relay/WebSocketRelayStage.java:538-541 (close frame ignored, closeHandler awaited), :575-580
   - QR-207 (LOW) — A client ping is answered by two pongs — Vert.x's local auto-pong and the relayed upstream pong — the first saying nothing about the upstream — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/relay/WebSocketRelayStage.java:545-556
   - Skills: pm-dev-java:java-core, pm-dev-java:java-quarkus, pm-dev-java:java-security
   - Persona: implementer
2. **Upstream egress clients: pool sizes, HTTP/2 windows, connection release.** Fix every finding listed here, highest severity first; each fix carries the regression test named in the Standing Constraints.
   - QR-007 (HIGH) — Stalled gRPC calls whose clients stop reading exhaust the single shared upstream HTTP/2 connection window and block every gRPC call to that upstream — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/upstream/EgressClients.java:238-253 (forced-HTTP/2 options), poolOptions (http2MaxSize default 1)
   - QR-008 (HIGH) — websocket_relay_cap above 50 has no effect: the WebSocket dialer is left at its 50-connection default with an unbounded wait queue, so the 51st concurrent relay hangs — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/upstream/EgressClients.java:187-194 (webSocketClient)
   - QR-019 (HIGH) — Releasing an upstream exchange closes the pooled HTTP/1.1 connection by reference, even when the exchange has fully completed and the connection is back in the pool serving another caller — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/upstream/DispatchStage.java:1884-1891 (resetUpstreamRequest); callers edge/terminal/TerminalDispatch.java (failed relay, step-up answerInstead)
   - QR-020 (HIGH) — Every upstream gets at most five concurrent HTTP/1.1 connections (an undocumented, unconfigurable Vert.x default); five slow readers take the upstream away from everyone and open its breaker — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/upstream/EgressClients.java:173-175 (poolOptionsFor sets only the wait queue); relay/ResponseStage.java:216-232 (no response-leg timer)
   - QR-043 (MEDIUM) — Caller cancellations are forwarded as RST_STREAM onto the single shared upstream HTTP/2 connection and can trip the upstream's reset-flood guard for everyone — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/upstream/EgressClients.java:238-253; edge/upstream/DispatchStage.java:1884-1891
   - QR-122 (LOW) — No test sends a request body of exactly max_body_bytes — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/upstream/DispatchStage.java:2953 (bytesSeen > maxBytes)
   - QR-123 (LOW) — The bound on requests waiting for an upstream connection is tested as a value, not as something the clients are built with — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/upstream/EgressClients.java (clientFor passes poolOptions); EgressClientsTest.boundsTheWaitQueueByTheAdmissionCap
   - QR-206 (LOW) — A single WebSocket frame larger than 65,536 bytes ends the relay; the limit is the undocumented Vert.x default, never set — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/upstream/EgressClients.java:187-194; doc/user/protocol-routes.adoc
   - QR-208 (LOW) — UPSTREAM_CIRCUIT_OPEN counts both the opening of a breaker and every request the open breaker refuses — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/upstream/UpstreamFailureMapper.java:111 (toGatewayException via classify) and :149 (recordBreakerTransition OPEN)
   - Skills: pm-dev-java:java-core, pm-dev-java:java-quarkus, pm-dev-java:java-security
   - Persona: implementer
3. **Admission, edge route and listener limits.** Fix every finding listed here, highest severity first; each fix carries the regression test named in the Standing Constraints.
   - QR-013 (HIGH) — A WebSocket relay permit is leaked until restart when the client leaves before the permit is acquired and the upstream then refuses or fails the dial — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/admission/EdgeAdmission.java:284-290 (tryAcquireWebSocketRelay); edge/terminal/TerminalDispatch.java:562,575-579; edge/relay/WebSocketRelayStage.java:303-322 (onUpstreamFailure); edge/GatewayEdgeRoute.java:641
   - QR-018 (HIGH) — Every WebSocket session leaks one slot of quarkus.http.limits.max-connections; after 4096 sessions the gateway refuses every new connection until restart — at api-sheriff/src/main/resources/application.properties:179 (max-connections=4096); doc/security-threat-model.adoc:1338-1345
   - QR-029 (MEDIUM) — Checks that run before the framing gate answer without retiring the connection, so a second defect in a request switches off the smuggling protection — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/GatewayEdgeRoute.java:711-722; edge/end/ConnectionRetirement.java:117-142
   - QR-091 (LOW) — A request with two Host headers is served instead of refused — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/request/EdgeRequests.java:116-119 (reads the first Host via raw.authority()); pipeline/FramingGate.java (no repeated-Host check)
   - QR-092 (LOW) — The comment at process() claims every escaping failure is answered; Errors and failures inside the rejection handler are not — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/GatewayEdgeRoute.java:698-708,819-823
   - QR-108 (LOW) — Some edge/detection tests promise more than they check, and @GeneratorsSource is not used at all in this area — at api-sheriff/src/test/java/de/cuioss/sheriff/gateway/edge/admission/ThreatAlertsTest.java:108-125; detection/SourceLedgerTest.java; edge/GatewayEdgeHeldAnswerBudgetTest.java
   - QR-156 (LOW) — The 405 for a method the gateway does not know is missing from the error metric and from enumeration detection, and the operator docs do not say so — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/GatewayEdgeRoute.java:712-714; doc/configuration/security-and-edge-hardening.adoc:424-430; doc/user/edge-security.adoc; doc/adr/0076-*.adoc:60-70
   - QR-158 (LOW) — The root package Javadoc says admission depends on no edge package; it depends on three — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/package-info.java:44-52; edge/admission/package-info.java; doc/adr/0068-*.adoc
   - QR-209 (LOW) — Two comments state something the code does not do: markFramingRejection has three callers, and a successful 101 carries neither header map — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/terminal/TerminalDispatch.java:1261-1265; doc/architecture/routing-and-forwarding.adoc
   - QR-234 (INFO) — Request state is shared between the event loop and the virtual thread through a plain HashMap — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/admission/EdgeAdmission.java (guards and hold keys put from the virtual thread, read by the end handler)
   - Skills: pm-dev-java:java-core, pm-dev-java:java-quarkus, pm-dev-java:java-security
   - Persona: security-expert
4. **Source detection and the edge documentation.** Fix every finding listed here, highest severity first; each fix carries the regression test named in the Standing Constraints.
   - QR-090 (LOW) — The source-detection bucket level has no upper limit, so one short flood keeps a source tripped for hours or weeks, and the documents give no magnitude — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/detection/SourceLedger.java:258; doc/user/edge-security.adoc:371,506-507; doc/development/source-detection-substrate.adoc:151-153
   - QR-157 (LOW) — The checklist for switching on block or delay omits the SNI-passthrough front, which turns all TLS-terminated clients into one source — at doc/user/edge-security.adoc:429-448; doc/development/source-detection-substrate.adoc; doc/adr/0076-*.adoc
   - QR-231 (INFO) — The count of 65,536 sources is a count of (source, host) pairs — at doc/adr/0076-*.adoc:297-299; doc/user/edge-security.adoc:384-385; correct in doc/development/source-detection-substrate.adoc:81
   - QR-232 (INFO) — Behind NAT64 all IPv4 clients share one source key — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/detection/SourceKeyResolver.java (IPv6 reduced to /64)
   - QR-233 (INFO) — Small text defects in the detection and framing docs and in a package-info, plus a missing live HTTP/1.1 corpus row — at doc/development/source-detection-substrate.adoc:39-41; doc/architecture/tls-and-inbound-security.adoc:97-102; doc/adr/0077; api-sheriff/.../edge/admission/package-info.java
   - Skills: pm-dev-java:java-core, pm-dev-java:java-quarkus, pm-dev-java:java-security, pm-documents:ref-asciidoc, pm-documents:ref-documentation
   - Persona: implementer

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

- OBSERVED: QR-006 — A WebSocket client that floods pings and never reads the answers grows the gateway heap until OutOfMemoryError, because Vert.x auto-pongs bypass all backpressure — confirmed by the adversarial verification of the review at `1547a67d`; read at `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/relay/WebSocketRelayStage.java` § `QR-006`
- OBSERVED: QR-007 — Stalled gRPC calls whose clients stop reading exhaust the single shared upstream HTTP/2 connection window and block every gRPC call to that upstream — confirmed by the adversarial verification of the review at `1547a67d`; read at `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/upstream/EgressClients.java` § `QR-007`
- OBSERVED: QR-008 — websocket_relay_cap above 50 has no effect: the WebSocket dialer is left at its 50-connection default with an unbounded wait queue, so the 51st concurrent relay hangs — confirmed by the adversarial verification of the review at `1547a67d`; read at `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/upstream/EgressClients.java` § `QR-008`
- OBSERVED: QR-009 — Nothing bounds how long a client may take to read a relayed HTTP response, so slow readers hold admission permits until they read, leave, or the 60s connection idle reap — confirmed by the adversarial verification of the review at `1547a67d`; read at `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/relay/ResponseStage.java` § `QR-009`
- OBSERVED: QR-013 — A WebSocket relay permit is leaked until restart when the client leaves before the permit is acquired and the upstream then refuses or fails the dial — confirmed by the adversarial verification of the review at `1547a67d`; read at `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/admission/EdgeAdmission.java` § `QR-013`
- OBSERVED: QR-018 — Every WebSocket session leaks one slot of quarkus.http.limits.max-connections; after 4096 sessions the gateway refuses every new connection until restart — confirmed by the adversarial verification of the review at `1547a67d`; read at `api-sheriff/src/main/resources/application.properties` § `QR-018`
  - verdict: contradicted | checked_at: 3167dab4 | by: quality-report-2026-12/analyze | rescoped: yes | evidence: QR-018 did not hold at the base: 20b0c16d (#732) added edge/relay/UpgradedConnectionClose.java, pinned by UpgradedConnectionCloseTest; the lane reported it as not reproducible
- OBSERVED: QR-019 — Releasing an upstream exchange closes the pooled HTTP/1.1 connection by reference, even when the exchange has fully completed and the connection is back in the pool serving another caller — confirmed by the adversarial verification of the review at `1547a67d`; read at `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/upstream/DispatchStage.java` § `QR-019`
- OBSERVED: QR-020 — Every upstream gets at most five concurrent HTTP/1.1 connections (an undocumented, unconfigurable Vert.x default); five slow readers take the upstream away from everyone and open its breaker — confirmed by the adversarial verification of the review at `1547a67d`; read at `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/upstream/EgressClients.java` § `QR-020`
- OBSERVED: all 34 findings listed under Deliverables carry a verification verdict (confirmed, corrected, known or unsettled, flagged per item where not confirmed) recorded at `1547a67d` — read at `.plan/orchestrator/quality-report-2026-12/archive/quality-report/findings.adoc` § `QR-NNN` and `.plan/orchestrator/quality-report-2026-12/archive/quality-report/method-and-coverage.adoc`
- OBSERVED: `f77c0834` differs from `1547a67d` only by the eight report files, which have since been moved into this epic's `archive/quality-report/` — read at `git diff --stat 1547a67d f77c0834`
- HYPOTHESIS: each finding still reproduces at the head the plan starts from — confirm/refute at the first file and symbol each finding names in its Deliverables line (verify-at-outline)
  - verdict: contradicted | checked_at: 3167dab4 | by: quality-report-2026-12/analyze | rescoped: yes | evidence: 33 of 34 findings reproduced; QR-018 was already fixed by 20b0c16d (#732) and is reported as not reproducible in the landing
- HYPOTHESIS: the recommendation recorded for each finding is the right fix — confirm/refute at `.plan/orchestrator/quality-report-2026-12/archive/quality-report/findings.adoc` § `QR-NNN` Recommendation against the implementing source (verify-at-outline)

## Expected Surface

- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/detection/SourceKeyResolver.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/detection/SourceLedger.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/GatewayEdgeRoute.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/admission/EdgeAdmission.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/package-info.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/relay/ResponseStage.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/relay/WebSocketRelayStage.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/request/EdgeRequests.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/terminal/TerminalDispatch.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/upstream/DispatchStage.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/upstream/EgressClients.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/upstream/UpstreamFailureMapper.java`
- OBSERVED: `api-sheriff/src/main/resources/application.properties`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/detection/SourceKeyResolverTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/detection/SourceLedgerTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/edge/`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/edge/terminal/`
- OBSERVED: `doc/architecture/routing-and-forwarding.adoc`
- OBSERVED: `doc/architecture/tls-and-inbound-security.adoc`
- OBSERVED: `doc/configuration/security-and-edge-hardening.adoc`
- OBSERVED: `doc/development/source-detection-substrate.adoc`
- OBSERVED: `doc/security-threat-model.adoc`
- OBSERVED: `doc/user/edge-security.adoc`
- OBSERVED: `doc/user/protocol-routes.adoc`
- HYPOTHESIS: `doc/LogMessages.adoc` [append]

## Dependencies and Sequencing

- Depends on: PLAN-10
- Overlaps with: other plans of this epic on `doc/security-threat-model.adoc` and `doc/LogMessages.adoc` (appends), and where named in the workstream charter.
- Adjacent to: QR-022, QR-023 and QR-040 (token validation) and the fifteen session findings in code Token Sheriff 0.9.11 replaces are owned by the epic `api-sheriff-tokensheriff-dedup` (PLAN-05 there), not by this epic.

## Hand-Off Command

```text
/land-spec .plan/orchestrator/quality-report-2026-12/plans/PLAN-01-edge-relay-upstream-availability.md
```

Append `effort=<level>` to name the effort. The queue row's lane is `runbook`.

## Write-Boundary

The plan implementing this spec touches only its own repository source and tests. It creates and edits
NO file under `.plan/orchestrator/` other than its own `inbox/{sender}-{seq}` message. The orchestrator
owns every other ledger write. The plan reports its outcome through its PR and its inbox message. See
`persona-plan-orchestrator/standards/orchestration-model.md` § Ledger Write-Boundary.
