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

- OBSERVED: QR-015 — When the upstream dies mid-body, the gateway ends the client response normally, so a cut-off answer looks complete (chunked) or the client hangs (Content-Length) — confirmed by the adversarial verification of the review at `1547a67d`; read at `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/terminal/TerminalDispatch.java` § `QR-015`
- OBSERVED: all 15 findings listed under Deliverables carry a verification verdict (confirmed, corrected, known or unsettled, flagged per item where not confirmed) recorded at `1547a67d` — read at `.plan/orchestrator/quality-report-2026-12/archive/quality-report/findings.adoc` § `QR-NNN` and `.plan/orchestrator/quality-report-2026-12/archive/quality-report/method-and-coverage.adoc`
- OBSERVED: `f77c0834` differs from `1547a67d` only by the eight report files, which have since been moved into this epic's `archive/quality-report/` — read at `git diff --stat 1547a67d f77c0834`
- HYPOTHESIS: each finding still reproduces at the head the plan starts from — confirm/refute at the first file and symbol each finding names in its Deliverables line (verify-at-outline)
- HYPOTHESIS: the recommendation recorded for each finding is the right fix — confirm/refute at `.plan/orchestrator/quality-report-2026-12/archive/quality-report/findings.adoc` § `QR-NNN` Recommendation against the implementing source (verify-at-outline)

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
