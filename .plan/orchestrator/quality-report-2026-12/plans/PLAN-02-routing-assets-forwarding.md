# PLAN-02: Routing, static assets and forward policy

epic: quality-report-2026-12
workstream: WS-01

> Staged plan spec — one shippable unit of work, implemented through `/land-spec` (runbook lane).
> This spec is SELF-SUFFICIENT: the emitted command is a one-line pointer and carries no brief.
> The full text, proof and recommendation of every finding named below is in
> `.plan/orchestrator/quality-report-2026-12/archive/quality-report/findings.adoc` under the heading `=== QR-NNN` (the review reports, archived in this epic).
> See `persona-plan-orchestrator/standards/orchestration-model.md` for the tier and hand-off contract.

## Objective

Fix the correctness and trust-boundary defects of route dispatch, static asset serving and the forward policy that do not depend on the cui-http 3.4 canonical-path contract (PLAN-09): truncated upstream answers that look complete, asset confinement and caching edge cases, and identity- or method-override headers forwarded unchanged by default.

Findings carried: 15 (1 HIGH, 7 MEDIUM, 6 LOW, 1 INFO). This is a deliberately large plan (plan profile `consolidating`, operator decision 2026-12-25): many findings of one code area are fixed in one pull request.

## Deliverables

1. **Static asset serving and path confinement.** Fix every finding listed here, highest severity first; each fix carries the regression test named in the Standing Constraints.
   - QR-032 (MEDIUM) — An authenticated upstream asset still carries CDN-Cache-Control, Surrogate-Control and Expires, so a targeted-cache CDN may store it despite the forced no-store — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/asset/AssetResponseEnvelope.java:220-243
   - QR-033 (MEDIUM) — The asset origin read timeout does not reliably cover the response body, and the test that claims it does only delays the headers — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/asset/UpstreamAssetSource.java:354-364; api-sheriff/src/test/java/de/cuioss/sheriff/gateway/asset/UpstreamAssetSourceHttpFetcherTest.java:94-96,179-190
   - QR-079 (LOW) — An upstream asset 3xx is relayed with the origin's Location, and its 401 with WWW-Authenticate — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/asset/UpstreamAssetSource.java:238-242; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/asset/AssetResponseEnvelope.java:204-243
   - QR-097 (LOW) — Asset confinement rejections are counted on a private counter nobody reads — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/asset/PathConfinement.java:78-81; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/assembly/AssetSources.java:72,80; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/asset/DirectoryAssetSource.java:151; api-sheriff/src/main/java/de/cuios
   - QR-098 (LOW) — Asset 405 answers carry no Allow header — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/asset/DirectoryAssetSource.java:253-255; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/asset/UpstreamAssetSource.java:206-208
   - QR-183 (LOW) — A directory asset route serves dotfiles, and no document says so — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/asset/PathConfinement.java:94-117
   - Skills: pm-dev-java:java-core, pm-dev-java:java-quarkus, pm-dev-java:java-security
   - Persona: implementer
2. **Terminal dispatch, relay end-of-stream and error mapping.** Fix every finding listed here, highest severity first; each fix carries the regression test named in the Standing Constraints.
   - QR-015 (HIGH) — When the upstream dies mid-body, the gateway ends the client response normally, so a cut-off answer looks complete (chunked) or the client hangs (Content-Length) — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/terminal/TerminalDispatch.java:1237-1251; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/relay/ResponseStage.java:381-388
   - QR-031 (MEDIUM) — A source: upstream asset origin overrides the gateway's configured security headers (HSTS, X-Frame-Options, CSP, CORS) — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/terminal/TerminalDispatch.java:958-975; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/asset/AssetResponseEnvelope.java:204-243
   - QR-034 (MEDIUM) — The uniform 404 and other gateway problem documents carry no Cache-Control: no-store — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/error/ErrorResponseWriter.java:640-663
   - QR-051 (MEDIUM) — The gateway's Vary replaces the upstream's Vary on relayed responses — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/relay/ResponseStage.java:239-247; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/pipeline/SecurityHeadersStage.java:272-285,351-363
   - Skills: pm-dev-java:java-core, pm-dev-java:java-quarkus, pm-dev-java:java-security
   - Persona: implementer
3. **Forward policy and identity headers, route matching, documentation.** Fix every finding listed here, highest severity first; each fix carries the regression test named in the Standing Constraints.
   - QR-053 (MEDIUM) — Repeated request headers lose every value but the first on the way to the upstream — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/forward/ForwardPolicyStage.java:391-418,665-673
   - QR-065 (MEDIUM) — The threat model does not mention request headers that carry an identity or override the method, and the gateway forwards them unchanged by default — at doc/security-threat-model.adoc:802-916 (GW-04) and STRIDE table 309-376; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/http/ConnectionHeaders.java:84-88 (PROVENANCE_OVERRIDE), :218-225 (REQUEST_STRIP)
   - QR-099 (LOW) — Headers nominated by a Connection field are forwarded, not removed — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/http/ConnectionHeaders.java
   - QR-184 (LOW) — Documentation that contradicts the code or itself (collected) — at doc/user/endpoint-routes.adoc:397-399; doc/security-threat-model.adoc:965-978; doc/user/context-path.adoc:205,354,424; doc/adr/0014-*.adoc; doc/user/portal.adoc:370-380
   - QR-241 (INFO) [verdict: unsettled] — Minor points (ROUTE-20) — placeholder entry with no concrete claim — at n/a
   - Skills: pm-dev-java:java-core, pm-dev-java:java-quarkus, pm-dev-java:java-security, pm-documents:ref-asciidoc, pm-documents:ref-documentation
   - Persona: security-expert
4. Residue of the PLAN-01 landing (#761, d55b4f9d), found by reading the merged code; confirm each point by a run before the fix. (a) BLOCKER candidate, reopens QR-006 and QR-060: edge/relay/WebSocketRelayStage.java resumeOnceDrained (about line 880) switches channel auto-read on for BOTH channels on every resume, also for a channel the relay never switched off, which may override the flow control of Vert.x for a paused connection; show with a test that runs a second hold and resume cycle with frames still queued whether the pending frames grow without bound, and restore auto-read only where the relay turned it off. (b) MAJOR: closeBoth (about line 963) switches reading on for both channels and never resumes the paused legs; a relay that ends while held back (idle timeout, upstream close, session end) against a peer that keeps sending and reads nothing may never complete its close; test a close while held. (c) MAJOR, QR-043 not fixed: edge/upstream/EgressClients.java spreads HTTP/2 streams to a further connection only past 100 concurrent streams, so a caller that opens and cancels calls in sequence still puts every RST_STREAM on one connection; fix it or correct the Javadoc of clientOptionsFor and the threat model to what holds, with a test of the cancel sequence. (d) QR-233 remainder: doc/adr/0077 and edge/admission/package-info.java. (e) QR-108 remainder: detection/SourceLedgerTest.java and edge/GatewayEdgeHeldAnswerBudgetTest.java. (f) statements that overstate: doc/security-threat-model.adoc on the bound of a WebSocket peer that does not read, and the class Javadoc of EgressClients (every client has a bounded wait queue; the WebSocket dialer has none).
   - Skills: pm-dev-java:java-core, pm-dev-java:java-quarkus, pm-dev-java:java-security
   - Persona: security-expert

**Done when:**

- For every HIGH and MEDIUM finding listed, a regression test fails at `f77c0834` and passes at the head; it has a positive and a negative case.
- For every LOW and INFO finding listed, the named behaviour or statement is corrected, with a test where the finding is about behaviour.
- A finding that does not reproduce at the head is reported in the landing message with the file and line that shows it, and is not silently dropped.
- `verify -Ppre-commit` and `verify` are green through the executor, and the tree carries no unattributed gate churn.
- The pull request's open Sonar read at the head lists zero new-code issues and zero hotspots left to review, with the rules left open named. A failed read is recorded as `unknown`, never as `0`.
- The landing message lists every finding id of this spec with one of: fixed (commit), not reproducible (evidence), deferred (reason and owner).
- For deliverable 4: each of the points (a), (b) and (c) is either shown not to occur by a test that would fail if it did, named in the landing message, or fixed with a test that fails without the fix; (d), (e) and (f) are corrected; the landing message states the outcome per point.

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

- OBSERVED: QR-015 — When the upstream dies mid-body, the gateway ends the client response normally, so a cut-off answer looks complete (chunked) or the client hangs (Content-Length) — confirmed by the adversarial verification of the review at `1547a67d`; read at `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/terminal/TerminalDispatch.java` § `QR-015`
  - verdict: corroborated | checked_at: d55b4f9d | by: quality-report-2026-12/cleanup | rescoped: n/a | evidence: archive/quality-report/findings.adoc § QR-015 carries Verdict Confirmed; that it still reproduces at the head is the HYPOTHESIS claim of this spec
- OBSERVED: all 15 findings listed under Deliverables carry a verification verdict (confirmed, corrected, known or unsettled, flagged per item where not confirmed) recorded at `1547a67d` — read at `.plan/orchestrator/quality-report-2026-12/archive/quality-report/findings.adoc` § `QR-NNN` and `.plan/orchestrator/quality-report-2026-12/archive/quality-report/method-and-coverage.adoc`
  - verdict: corroborated | checked_at: d55b4f9d | by: quality-report-2026-12/cleanup | rescoped: n/a | evidence: 15 finding ids under Deliverables (claim: 15); each has an entry in archive/quality-report/findings.adoc, whose header records every item as verified (missing: none)
- OBSERVED: `f77c0834` differs from `1547a67d` only by the eight report files, which have since been moved into this epic's `archive/quality-report/` — read at `git diff --stat 1547a67d f77c0834`
  - verdict: corroborated | checked_at: d55b4f9d | by: quality-report-2026-12/cleanup | rescoped: n/a | evidence: git diff --stat 1547a67d f77c0834: 8 files, all under doc/quality-report/
- HYPOTHESIS: each finding still reproduces at the head the plan starts from — confirm/refute at the first file and symbol each finding names in its Deliverables line (verify-at-outline)
  - verdict: unverifiable | checked_at: d55b4f9d | by: quality-report-2026-12/cleanup | rescoped: n/a | evidence: not read finding by finding; 6 of 16 files cited under Deliverables changed between f77c0834 and d55b4f9d (#758, #760, #761): ErrorResponseWriter.java, ResponseStage.java, TerminalDispatch.java, security-threat-model.adoc, endpoint-routes.adoc, portal.adoc; the lane confirms each finding before it builds on it
- HYPOTHESIS: the recommendation recorded for each finding is the right fix — confirm/refute at `.plan/orchestrator/quality-report-2026-12/archive/quality-report/findings.adoc` § `QR-NNN` Recommendation against the implementing source (verify-at-outline)
  - verdict: unverifiable | checked_at: d55b4f9d | by: quality-report-2026-12/cleanup | rescoped: n/a | evidence: a recommendation is confirmed by the fix and its test, which the plan writes; nothing to read before

## Expected Surface

- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/asset/AssetResponseEnvelope.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/asset/DirectoryAssetSource.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/asset/PathConfinement.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/asset/UpstreamAssetSource.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/assembly/AssetSources.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/error/ErrorResponseWriter.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/relay/ResponseStage.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/terminal/TerminalDispatch.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/forward/ForwardPolicyStage.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/http/ConnectionHeaders.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/pipeline/SecurityHeadersStage.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/asset/AssetResponseEnvelopeTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/asset/DirectoryAssetSourceTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/asset/PathConfinementTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/asset/UpstreamAssetSourceHttpFetcherTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/asset/UpstreamAssetSourceTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/edge/assembly/`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/edge/error/ErrorResponseWriterTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/edge/relay/ResponseStageTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/edge/terminal/`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/forward/ForwardPolicyStageTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/http/ConnectionHeadersTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/pipeline/SecurityHeadersStageTest.java`
- OBSERVED: `doc/security-threat-model.adoc`
- OBSERVED: `doc/user/context-path.adoc`
- OBSERVED: `doc/user/endpoint-routes.adoc`
- OBSERVED: `doc/user/portal.adoc`
- HYPOTHESIS: `doc/LogMessages.adoc` [append]
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/relay/WebSocketRelayStage.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/upstream/EgressClients.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/admission/package-info.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/edge/relay/`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/edge/upstream/EgressClientsTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/detection/SourceLedgerTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/edge/GatewayEdgeHeldAnswerBudgetTest.java`
- OBSERVED: `doc/adr/0077-The_unenforced_rate_limit_key_is_kept_parsed_and_warned_at_boot.adoc`

## Dependencies and Sequencing

- Depends on: PLAN-10
- Overlaps with: other plans of this epic on `doc/security-threat-model.adoc` and `doc/LogMessages.adoc` (appends), and where named in the workstream charter.
- Adjacent to: QR-022, QR-023 and QR-040 (token validation) and the fifteen session findings in code Token Sheriff 0.9.11 replaces are owned by the epic `api-sheriff-tokensheriff-dedup` (PLAN-05 there), not by this epic.

## Hand-Off Command

```text
/land-spec .plan/orchestrator/quality-report-2026-12/plans/PLAN-02-routing-assets-forwarding.md
```

Append `effort=<level>` to name the effort. The queue row's lane is `runbook`.

## Write-Boundary

The plan implementing this spec touches only its own repository source and tests. It creates and edits
NO file under `.plan/orchestrator/` other than its own `inbox/{sender}-{seq}` message. The orchestrator
owns every other ledger write. The plan reports its outcome through its PR and its inbox message. See
`persona-plan-orchestrator/standards/orchestration-model.md` § Ledger Write-Boundary.
