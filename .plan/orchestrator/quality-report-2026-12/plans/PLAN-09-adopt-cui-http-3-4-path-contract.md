# PLAN-09: Adopt the cui-http 3.4 canonical-path contract

epic: quality-report-2026-12
workstream: WS-01

> Staged plan spec — one shippable unit of work, implemented through `/land-spec` (runbook lane).
> This spec is SELF-SUFFICIENT: the emitted command is a one-line pointer and carries no brief.
> The full text, proof and recommendation of every finding named below is in
> `.plan/orchestrator/quality-report-2026-12/archive/quality-report/findings.adoc` under the heading `=== QR-NNN` (the review reports, archived in this epic).
> See `persona-plan-orchestrator/standards/orchestration-model.md` for the tier and hand-off contract.

## Objective

Replace the gateway's decode-then-forward handling with the cui-http 3.4 canonical-path contract: route on the decoded form, forward the validated wire form, never validate an already-decoded value a second time, and remove a client's other spelling of a header name the operator sets. This closes the percent-decoding defects on the HTTP, WebSocket and asset paths. The upgrade to cui-http 3.4 and its rule for a `;` or `%3B` in a path (QR-003, QR-188, QR-194) land before it in PLAN-10: refused, except where the gateway-wide profile is `lenient`.

Findings carried: 8 (3 HIGH, 3 MEDIUM, 2 LOW). This is a deliberately large plan (plan profile `consolidating`, operator decision 2026-12-25): many findings of one code area are fixed in one pull request.

## Deliverables

1. **Canonical path: route on decoded, forward the validated wire form.** Build it on `URLPathValidationPipeline.validateWirePath(String)`, which returns a `CanonicalPath` with `decoded()` (route and authorise on it) and `wire()` (forward it), for HTTP, gRPC and WebSocket alike. The per-route re-run of QR-047 validates the raw path of the request, never the decoded one. Fix every finding listed here, highest severity first; each fix carries the regression test named in the Standing Constraints.
   - QR-011 (HIGH) [verdict: corrected] — The gateway forwards the percent-decoded canonical path to the upstream without re-encoding, so %25/non-ASCII/%7C reach the upstream changed and an encoded space makes the request hang and ties up the upstream connection — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/upstream/DispatchStage.java:592-602 (upstreamRequestUri); api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/request/EdgeRequests.java:206-234; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/pipeline/BasicChecksStage.java:158
   - QR-012 (HIGH) — A WebSocket relay dials the upstream with the decoded canonical path; when that path is not a valid URI the Vert.x connect future never completes, leaking the admission permit and the established upstream socket — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/terminal/TerminalDispatch.java:533-539,576; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/relay/WebSocketRelayStage.java:246-260; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/upstream/EgressClients.java:187-194; vertx-co — state at 748f7a59: since #761 the upgrade gate parses the inbound request target and the dial carries a handshake timeout (`WebSocketRelayStage`, about line 355). The URI that is dialled is still built from the decoded path (`TerminalDispatch.java:544-550`). By the finding the timeout is not armed when the URI cannot be parsed; confirm by a run.
   - QR-017 (HIGH) — A request path with a percent-encoded space (%20) poisons a pooled upstream HTTP/1.1 connection; five such requests take the whole upstream offline for about a minute — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/upstream/DispatchStage.java:592-602,896-908; edge/upstream/EgressClients.java:174; edge/request/EdgeRequests.java:228-234 — state at 748f7a59: `upstreamRequestUri` is at `DispatchStage.java:601-611`; #764 changed the Javadoc of `EgressClients` only.
   - QR-047 (MEDIUM) [verdict: corrected] — A route whose security_filter diverges the SecurityConfiguration re-validates the already-decoded canonical path, rejecting ordinary URLs with a space, umlaut, percent or pipe — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/pipeline/ThoroughChecksStage.java:155-178 (guard at 175), 230-245 (reRunPipelines validates canonicalPath)
   - QR-073 (LOW) [verdict: known] — The claim that a client cannot remove the header its trusted proxy appends is stated as fact in four places, but some buggy front proxies let the client do exactly that — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/admission/SourceKeys.java:67-68; detection/SourceKeyResolver.java:63-64; forward/ForwardedClientResolution.java:50-51; doc/configuration/routing-and-forwarding.adoc:902-903
   - Skills: pm-dev-java:java-core, pm-dev-java:java-quarkus, pm-dev-java:java-security, pm-dev-java-cui:cui-http
   - Persona: security-expert
2. **Asset confinement on the single-decode contract.** Confinement holds only a decoded path, so it uses `URLPathValidationPipeline.validateDecodedPath(String)`, and an upstream asset source requests the wire form. Fix every finding listed here, highest severity first; each fix carries the regression test named in the Standing Constraints.
   - QR-052 (MEDIUM) — Assets whose names contain a space, a non-ASCII letter or a percent sign cannot be served because the path is decoded once and then validated again as if still encoded — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/asset/PathConfinement.java:94-117; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/terminal/TerminalDispatch.java:293-300 — state at 748f7a59: `TerminalDispatch.dispatchAndRelay` (about line 305) hands the decoded remainder to the source. `UpstreamAssetSource.upstreamUri` (about line 287) encodes it once with the multi-argument `URI` constructor, from a remainder rebuilt off a relativized `Path`; when the source requests the wire form, that construction goes, or the path is encoded twice.
   - From the landing of PLAN-10 (`landings/PLAN-10.md`, L3-1) — An asset route refuses a `;` in the path on a `lenient` gateway. Since #764 `GatewayEdgeRoute` (line 474) builds one shared `PathConfinement`, fixed to `strict` and on the gateway's event counter, and hands it to both sources through `AssetSources.assetSourceFor`, so `GET /assets/app;v=1.js` (or `%3B`) passes the pre-route check and is then answered `404`. The section "What `lenient` admits in a path" says it is admitted. Give the confinement the path-parameter policy the route resolves to (the rule of the operator decision of 2026-12-27); that needs one confinement per policy, or the policy per call, on the same shared event counter (QR-097, landed with #764); a test shows that the edge route counts a rejected asset path there, which no test shows today (`landings/PLAN-02.md` L2-1). Every other refusal of the confinement stays at `strict`. Tests on both source types: admitted under `lenient`, refused under `strict`, and a traversal that carries a parameter (`..;/`, `.;x`) refused under both; prove that refusal on `PathConfinement` itself or on the upstream source, because `DirectoryAssetSource.addressesHiddenName` refuses every segment with a leading dot and would keep such a test green without the rule. State the asset case in that section — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/GatewayEdgeRoute.java:474,488; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/assembly/AssetSources.java:67; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/assembly/AssetSourceFactory.java; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/assembly/RouteAssembler.java:146
   - Skills: pm-dev-java:java-core, pm-dev-java:java-quarkus, pm-dev-java:java-security, pm-dev-java-cui:cui-http
   - Persona: implementer
3. **Header-name folding and forwarded-header statements.** Remove a client header with `HeaderNameFold.isOtherSpellingOfAny(managedNames, name)`; the filter's own `blocked_header_names` folds, and since #764 the forward policy folds its deny list and its never-forward names; the merge of `set_headers` does not. The removal belongs directly before `headers.putAll(forwardConfig.setHeaders())` in `ForwardPolicyStage.process` (about line 374), after `removeConnectionNominated`. For QR-130, 3.4 adds `ForwardedResolverConfig.Builder.managedFamilies(..)`, `unmanagedHeaderNames()` and `managedHeaderNames()`: decide whether the gateway adopts them or the ADR states the capability as unsupported, and record the choice in the ADR. Fix every finding listed here, highest severity first; each fix carries the regression test named in the Standing Constraints.
   - QR-035 (MEDIUM) — A client can smuggle an underscore spelling of an operator's set_headers name to the upstream — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/forward/ForwardPolicyStage.java:338-348
   - QR-130 (LOW) — ADR-0003 presents stripping an unmanaged forwarded-header family as a gateway capability in one place and calls it unimplemented and unsupported in others — at doc/adr/0003-...adoc:36 against :88-90,132,165
   - Skills: pm-dev-java:java-core, pm-dev-java:java-quarkus, pm-dev-java:java-security, pm-dev-java-cui:cui-http, pm-documents:ref-asciidoc, pm-documents:ref-documentation
   - Persona: security-expert
4. Residue of the PLAN-02 and PLAN-08 landings (#764, #769, #767). (a) MAJOR, conditional, older than both plans (landings/PLAN-08.md L3-1): PipelineRequest.addResponseSetCookie (about line 452) puts Cache-Control: no-store on a response the gateway adds a cookie to, and ResponseStage.applyGatewayHeaders (about line 306) relays the cache-targeted fields the upstream sent (CDN-Cache-Control and the other RFC 9213 fields, Surrogate-Control, Edge-Control, X-Accel-Expires, Expires, Age). A cache that follows one of them and stores Set-Cookie hands one caller's session cookie to another. Remove every field StorageDirectiveHeaders.defeatsNoStore names from a relayed response the gateway adds a cookie to, on the HTTP and the gRPC path; a response without a gateway cookie keeps them. Then correct GW-17, which states the gap as not controlled. (b) Untrue statement with a defect behind it, brought in by #764 (landings/PLAN-02.md L3-1): RouteSelectionStage matches match.headers on the first line of a header (PipelineRequest.singleValueHeaders), while ForwardPolicyStage forwards every line joined, so a client can have a route chosen on one value and hand the upstream two. The class Javadoc of ForwardPolicyStage and doc/configuration/routing-and-forwarding.adoc name Authorization and the three Sec-Fetch headers as the only ones judged on one line. Choose one rule for a repeated header that a route of the table matches on: it crosses as the judged first line alone, or the request is refused; state the rule in both places. (c) Stale statement: doc/resources/diagrams/asset-and-redirect-actions.svg says 5 s connect / 10 s read; since #764 and #769 the 10 s bound the whole exchange
   - Skills: pm-dev-java:java-core, pm-dev-java:java-quarkus, pm-dev-java:java-security, pm-documents:ref-asciidoc, pm-documents:ref-svg-diagrams
   - Persona: security-expert
5. QR-043, resets of cancelled calls on one upstream HTTP/2 connection (operator decision of 2027-01-01, handle-open item 1). A call a client cancels is forwarded as RST_STREAM (DispatchStage.resetUpstreamRequest, about line 1910). The client for an HTTP/2 upstream opens a further connection only once 100 streams are open together (EgressClients.HTTP2_STREAMS_PER_CONNECTION), so the resets of calls cancelled one after the other, by one client or by many, reach the upstream on one connection, and an upstream that limits resets per connection (this gateway's own listener: 200 in 30 s) ends every call in flight on it. Count the resets per upstream connection and take a connection out of use for new calls before a fixed number within a window is reached; calls in flight on it run to their end, and new calls use another connection. HYPOTHESIS, confirm by a run before the fix: Vert.x 5 lets the gateway retire one pooled client connection this way without ending the streams on it (not checked by the orchestrator). If that is refuted, change no behaviour, report it in the landing message with the evidence and leave QR-043 open with the operator. Bound the number of connections that are being retired, so that a flood of cancelled calls cannot open connections without limit
   - Skills: pm-dev-java:java-core, pm-dev-java:java-quarkus, pm-dev-java:java-security
   - Persona: security-expert

**Done when:**

- For every HIGH and MEDIUM finding listed, a regression test fails at `f77c0834` and passes at the head; it has a positive and a negative case.
- For every LOW and INFO finding listed, the named behaviour or statement is corrected, with a test where the finding is about behaviour.
- A finding that does not reproduce at the head is reported in the landing message with the file and line that shows it, and is not silently dropped.
- `verify -Ppre-commit` and `verify` are green through the executor, and the tree carries no unattributed gate churn.
- The pull request's open Sonar read at the head lists zero new-code issues and zero hotspots left to review, with the rules left open named. A failed read is recorded as `unknown`, never as `0`.
- The landing message lists every finding id of this spec with one of: fixed (commit), not reproducible (evidence), deferred (reason and owner).
- For (a) a test fails before the fix: a relayed response with a gateway cookie carries none of the cache-targeted fields the upstream sent, and the control without a gateway cookie keeps them. For (b) a test fails before the fix: a header a route matches on, sent on two lines, never reaches the upstream with a value the route selection did not judge; a repeated header no route matches on still crosses with every line. The Javadoc, the routing page, GW-17 and the diagram text of (c) state what the code does.
- A test that fails before the fix cancels more calls in sequence than the chosen number, against an upstream that counts resets per connection: no connection carries more than that number within the window, a call in flight on a retired connection ends normally, and the number of open connections stays bounded. The control, with fewer cancelled calls, stays on one connection. callsCancelledInSequenceResetOnOneConnection, the Javadoc of EgressClients and the residual statement in the threat model state the new behaviour. If the hypothesis is refuted, the evidence is in the landing message and nothing else changes.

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

- OBSERVED: QR-011 — The gateway forwards the percent-decoded canonical path to the upstream without re-encoding, so %25/non-ASCII/%7C reach the upstream changed and an encoded space makes the request hang and ties up the upstream connection — confirmed by the adversarial verification of the review at `1547a67d`; read at `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/upstream/DispatchStage.java` § `QR-011`
  - verdict: corroborated | checked_at: 748f7a59 | by: quality-report-2026-12/cleanup | rescoped: n/a | evidence: archive/quality-report/findings.adoc carries the verdict; the site still shows it at 748f7a59 (DispatchStage.java:601-611)
- OBSERVED: QR-012 — A WebSocket relay dials the upstream with the decoded canonical path; when that path is not a valid URI the Vert.x connect future never completes, leaking the admission permit and the established upstream socket — confirmed by the adversarial verification of the review at `1547a67d`; read at `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/terminal/TerminalDispatch.java` § `QR-012`
  - verdict: corroborated | checked_at: 748f7a59 | by: quality-report-2026-12/cleanup | rescoped: n/a | evidence: decoded path still dialled (TerminalDispatch.java:544-550); the future that never completes was not re-run
- OBSERVED: QR-017 — A request path with a percent-encoded space (%20) poisons a pooled upstream HTTP/1.1 connection; five such requests take the whole upstream offline for about a minute — confirmed by the adversarial verification of the review at `1547a67d`; read at `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/upstream/DispatchStage.java` § `QR-017`
  - verdict: corroborated | checked_at: 748f7a59 | by: quality-report-2026-12/cleanup | rescoped: n/a | evidence: same construction (DispatchStage.java:601-611); the poisoned connection was not re-run
- OBSERVED: all 8 findings listed by QR number under Deliverables carry a verification verdict (confirmed, corrected, known or unsettled, flagged per item where not confirmed) recorded at `1547a67d` — read at `.plan/orchestrator/quality-report-2026-12/archive/quality-report/findings.adoc` § `QR-NNN` and `.plan/orchestrator/quality-report-2026-12/archive/quality-report/method-and-coverage.adoc`
  - verdict: corroborated | checked_at: 748f7a59 | by: quality-report-2026-12/cleanup | rescoped: n/a | evidence: 8 finding ids, each with an entry in the archived report; counted by a read-only leaf
- OBSERVED: `f77c0834` differs from `1547a67d` only by the eight report files, which have since been moved into this epic's `archive/quality-report/` — read at `git diff --stat 1547a67d f77c0834`
  - verdict: corroborated | checked_at: 748f7a59 | by: quality-report-2026-12/cleanup | rescoped: n/a | evidence: git diff --name-only 1547a67d f77c0834: 8 files under doc/quality-report/
- HYPOTHESIS: each finding still reproduces at the head the plan starts from — confirm/refute at the first file and symbol each finding names in its Deliverables line (verify-at-outline)
  - verdict: corroborated | checked_at: 748f7a59 | by: quality-report-2026-12/cleanup | rescoped: n/a | evidence: a read-only leaf read all 8 at 748f7a59: all reproduce, QR-035 narrowed by #764; re-read by the orchestrator: QR-011, 012, 017, 035, 047, 052
- HYPOTHESIS: the recommendation recorded for each finding is the right fix — confirm/refute at `.plan/orchestrator/quality-report-2026-12/archive/quality-report/findings.adoc` § `QR-NNN` Recommendation against the implementing source (verify-at-outline)
  - verdict: unverifiable | checked_at: 748f7a59 | by: quality-report-2026-12/cleanup | rescoped: n/a | evidence: confirmed only by the fix and its test
- OBSERVED: cui-http 3.4 ships `validateWirePath` and `validateDecodedPath`, both returning a `CanonicalPath` with the decoded and the wire form, and `HeaderNameFold` — read at cui-http tag `3.4`, `cui-http-core/src/main/java/de/cuioss/http/security/pipeline/URLPathValidationPipeline.java` § `validateWirePath` and `doc/upgrade-notes.adoc` § 3.4
  - verdict: corroborated | checked_at: 748f7a59 | by: quality-report-2026-12/cleanup | rescoped: n/a | evidence: the cui-http 3.4 jar holds the two methods and HeaderNameFold; the dependency is unchanged since 3c7a194d
- OBSERVED: the wire form is rebuilt from the decoded path, not copied from the request: under `strict` and `paranoid` both forms carry the Unicode-folded path, an escaped sub-delimiter comes back unescaped (`%2B` as `+`), and a path whose wire form exceeds the length limit is refused with `PATH_TOO_LONG` — read at cui-http tag `3.4`, `URLPathValidationPipeline.java` § `validateWirePath`. The tests and the documentation state these three effects.
  - verdict: unverifiable | checked_at: 748f7a59 | by: quality-report-2026-12/cleanup | rescoped: n/a | evidence: library behaviour, settled by a run
- OBSERVED: under `lenient` the library decodes `%2F` to a `/` in both forms, so the encoded-separator refusal of `CanonicalPathGuard` stays necessary; `lenient` also admits a path parameter, and a `%3B` comes back as a live `;` in the wire form, which stays the documented behaviour of that profile (operator decision, 2026-12-27) — read at cui-http tag `3.4`, `URLPathValidationPipeline.java` § `validateWirePath`
  - verdict: unverifiable | checked_at: 748f7a59 | by: quality-report-2026-12/cleanup | rescoped: n/a | evidence: library behaviour, settled by a run

## Expected Surface

- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/asset/DirectoryAssetSource.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/asset/PathConfinement.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/asset/UpstreamAssetSource.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/assembly/AssetSources.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/admission/SourceKeys.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/relay/WebSocketRelayStage.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/request/EdgeRequests.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/terminal/TerminalDispatch.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/upstream/DispatchStage.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/upstream/EgressClients.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/forward/ForwardPolicyStage.java`
- HYPOTHESIS: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/forward/ForwardedClientResolution.java`
- OBSERVED: `doc/adr/`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/pipeline/BasicChecksStage.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/pipeline/CanonicalPathGuard.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/pipeline/ThoroughChecksStage.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/asset/DirectoryAssetSourceTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/asset/PathConfinementTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/asset/UpstreamAssetSourceTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/edge/admission/SourceKeysTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/edge/relay/WebSocketRelayStageTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/edge/terminal/`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/edge/upstream/DispatchStageTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/edge/upstream/EgressClientsTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/forward/ForwardPolicyStageTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/pipeline/BasicChecksStageTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/pipeline/CanonicalPathGuardTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/pipeline/ThoroughChecksStageTest.java`
- OBSERVED: `doc/configuration/routing-and-forwarding.adoc`
- OBSERVED: `doc/configuration/security-and-edge-hardening.adoc`
- HYPOTHESIS: `doc/LogMessages.adoc` [append]
- HYPOTHESIS: `doc/security-threat-model.adoc` [append]
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/pipeline/PipelineRequest.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/pipeline/RouteSelectionStage.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/relay/ResponseStage.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/http/StorageDirectiveHeaders.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/edge/GatewayEdgeGatewayCookieTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/edge/relay/ResponseStageTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/forward/ForwardPolicyClientHeaderIntegrityTest.java`
- OBSERVED: `doc/resources/diagrams/asset-and-redirect-actions.svg` [append]
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/GatewayEdgeRoute.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/assembly/AssetSourceFactory.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/assembly/RouteAssembler.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/edge/assembly/RouteAssemblerTest.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/detection/SourceKeyResolver.java`
- HYPOTHESIS: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/runtime/ForwardedTrust.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/upstream/GrpcDispatchStage.java`

## Dependencies and Sequencing

- Depends on: PLAN-10, PLAN-01, PLAN-02
- Overlaps with: PLAN-01 and PLAN-02 on the dispatch and asset files, and PLAN-10 on `CanonicalPathGuard`; it runs after all three have landed.
- Adjacent to: QR-022, QR-023 and QR-040 (token validation) and the fifteen session findings in code Token Sheriff 0.9.11 replaces are owned by the epic `api-sheriff-tokensheriff-dedup` (PLAN-05 there), not by this epic.

## Hand-Off Command

```text
/land-spec .plan/orchestrator/quality-report-2026-12/plans/PLAN-09-adopt-cui-http-3-4-path-contract.md
```

Append `effort=<level>` to name the effort. The queue row's lane is `runbook`.

## Write-Boundary

The plan implementing this spec touches only its own repository source and tests. It creates and edits
NO file under `.plan/orchestrator/` other than its own `inbox/{sender}-{seq}` message. The orchestrator
owns every other ledger write. The plan reports its outcome through its PR and its inbox message. See
`persona-plan-orchestrator/standards/orchestration-model.md` § Ledger Write-Boundary.
