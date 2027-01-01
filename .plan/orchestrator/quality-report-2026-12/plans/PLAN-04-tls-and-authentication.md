# PLAN-04: TLS termination, trust and authentication stage

epic: quality-report-2026-12
workstream: WS-03

> Staged plan spec — one shippable unit of work, implemented through `/land-spec` (runbook lane).
> This spec is SELF-SUFFICIENT: the emitted command is a one-line pointer and carries no brief.
> The full text, proof and recommendation of every finding named below is in
> `.plan/orchestrator/quality-report-2026-12/archive/quality-report/findings.adoc` under the heading `=== QR-NNN` (the review reports, archived in this epic).
> See `persona-plan-orchestrator/standards/orchestration-model.md` for the tier and hand-off contract.

## Objective

Close the TLS and authentication defects that are not token-library matters: a certificate reload that drops inbound mTLS, the TLS floor and the cipher allowlist, trust levers that are documented but read by no outbound leg, reload periods without effect, and the authentication-stage edge cases. After this plan the TLS posture written in the configuration is the posture after every reload.

Findings carried: 16 (1 HIGH, 2 MEDIUM, 10 LOW, 3 INFO). This is a deliberately large plan (plan profile `consolidating`, operator decision 2026-12-25): many findings of one code area are fixed in one pull request.

## Deliverables

1. **Inbound TLS: customizers, reload, shutdown ordering.** Fix every finding listed here, highest severity first; each fix carries the regression test named in the Standing Constraints.
   - QR-001 (HIGH) — A terminated-listener certificate reload rebuilds the TLS options from the bucket plus the quarkus client-auth value and never re-runs the gateway customizers, so a reload silently drops inbound mTLS, the TLS floor and the cipher allowlist — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/tls/MtlsServerCustomizer.java:73-89; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/tls/TlsServerCustomizer.java:113-173; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/tls/ServerTlsDeclarationGate.java:231-276 (no reload-period gate)
   - QR-048 (MEDIUM) — When the SNI front is active, a relay leg that closes triggers an immediate close of the other leg before its write queue drains, truncating the tail of a large response on backend-initiated close — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/tls/PassthroughRelay.java:297-344 (start/wire/closeBoth); api-sheriff/src/main/java/de/cuioss/sheriff/gateway/tls/SniFrontListener.java:747,753
   - QR-069 (LOW) — A WARN is written for every front connection without a usable SNI (ApiSheriff-107) and for every refused WebSocket origin, with no rate limit, unlike the front's saturation refusal (ApiSheriff-146) which is capped to one per reason per 60s — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/tls/SniFrontListener.java:751 (CLIENT_HELLO_FAIL_CLOSED), 220-224 (SATURATION_WARN_INTERVAL=60s for FRONT_CONNECTION_REFUSED); api-sheriff/src/main/java/de/cuioss/sheriff/gateway/pipeline/OriginValidationStage.java:86
   - QR-106 (LOW) — The mandated CUI test generators are used in about a third of the test files and the preferred @GeneratorsSource hardly at all; in the pipeline/auth/tls packages no @ParameterizedTest uses a generator source — at api-sheriff/src/test/java/de/cuioss/sheriff/gateway/{pipeline,auth,tls}; api-sheriff/src/test/java/de/cuioss/sheriff/gateway/tls/PassthroughRelayTest.java:122
   - QR-135 (LOW) — PassthroughRelay's Javadoc and test claim a graceful FIN is propagated as a half-close, but a read-EOF fires closeHandler -> closeBoth, which closes both legs — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/tls/PassthroughRelay.java:300-301,321-323,331-339; api-sheriff/src/test/java/de/cuioss/sheriff/gateway/tls/PassthroughRelayTest.java:135-150
   - QR-226 (INFO) — Established passthrough relays are not counted by any cap; the front's bounds (1024 undecided, 256/source, 128/target dial) count only undecided and dialling connections — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/tls/SniFrontListener.java:83-166,204-224 (caps and release); doc/user/tls-edge.adoc:195-260; doc/development/tls-edge.adoc:83-125
   - Skills: pm-dev-java:java-core, pm-dev-java:java-quarkus, pm-dev-java:java-security
   - Persona: security-expert
2. **Authentication stage and JWKS trust resolution.** Fix every finding listed here, highest severity first; each fix carries the regression test named in the Standing Constraints.
   - QR-105 (LOW) — The one-refresh-per-window bound for unknown key ids is implemented with an atomic compare-and-set but tested only with 1000 sequential lookups on one thread, so the atomicity the bound rests on under parallel requests is not proven — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/auth/RetryingJwksLoader.java:600-604 (nextClaimAllowed.compareAndSet); api-sheriff/src/test/java/de/cuioss/sheriff/gateway/auth/RetryingJwksLoaderTest.java:1257-1292
   - QR-137 (LOW) — A reload-period on an outbound trust profile has no effect: the JWKS/OIDC legs capture one SSLContext and the upstream clients one TrustOptions at boot, and no document says a CA change needs a restart for the outbound legs — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/auth/JwksTrustProfileResolver.java:182-199 (createSSLContext once); api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/upstream/EgressClients.java:141-143 (upstreamTrustOptions once); doc/configuration/tls-and-egress.adoc; doc/configuration/a — state at 748f7a59: GW-19 (#767) states that the egress profiles are read at boot; the `tls-and-egress` and authentication pages do not.
   - QR-216 (INFO) — Several small test weaknesses: a null->NPE used as proof of a call, missing route/origin edge cases, a backpressure test that cannot observe the close-truncation, and a cap test asserting a value stage 1 would have refused — at api-sheriff/src/test/java/de/cuioss/sheriff/gateway/auth/TokenValidatorProducerTest.java:~1190; pipeline/VerbGateStageTest.java; pipeline/OriginValidationStageTest.java; pipeline/ThoroughChecksStageTest.java; tls/PassthroughRelayTest.java:121-127
   - QR-225 (INFO) — During the first load of an issuer's key set a bearer request blocks up to five seconds on the load future instead of being refused at once, contrary to the ADR-0063 wording that no request thread awaits a JWKS request — at token-sheriff-0.9.10 IssuerConfigCache.java:60 (LOADING_WAIT_SECONDS=5), 221-228 (awaitLoadingConfig: future.get(5, SECONDS)); api-sheriff/src/main/java/de/cuioss/sheriff/gateway/auth/TokenValidatorProducer.java; doc/configuration/authentication-and-oidc.adoc (_jwks_readiness)
   - Skills: pm-dev-java:java-core, pm-dev-java:java-quarkus, pm-dev-java:java-security
   - Persona: implementer
3. **Outbound trust, pipeline interaction and TLS documentation.** Fix every finding listed here, highest severity first; each fix carries the regression test named in the Standing Constraints.
   - QR-024 (MEDIUM) — The Quarkus <default> TLS bucket (QUARKUS_TLS_TRUST_STORE_P12_PATH) is documented and audited as an outbound trust lever, but no outbound leg reads it, so narrowing trust through it moves nothing while the boot audit reports it as in effect — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/upstream/EgressClients.java:137-143; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/auth/JwksTrustProfileResolver.java:182-199; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/tls/DefaultTrustSourceAudit.java:12-39,218; doc/configurat
   - QR-085 (LOW) — Vary: Origin is added only when an allowed Origin is reflected; a response to a request with no (or a refused) Origin omits it although CORS header presence varies by Origin, and a test pins the wrong reasoning — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/pipeline/SecurityHeadersStage.java:351-363; api-sheriff/src/test/java/de/cuioss/sheriff/gateway/pipeline/SecurityHeadersStageTest.java:224-236; doc/configuration/security-and-edge-hardening.adoc:638
   - QR-104 (LOW) — BasicChecksStage limits are tested only at limit+1 (never at the accepted maximum) and its header-name check is not tested at all — at api-sheriff/src/test/java/de/cuioss/sheriff/gateway/pipeline/BasicChecksStageTest.java:156-215,227-377; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/pipeline/BasicChecksStage.java:187
   - QR-136 (LOW) — Responses written before the pipeline (429 blocked source, 503 admission cap / rejected executor, 405 unparsable method, transport 400/413/431) do not carry the global response-header block, contrary to two user docs — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/admission/SourceGate.java:284-293 (answerBlocked); api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/GatewayEdgeRoute.java:617 (503), 719 (securityHeadersStage.process); doc/configuration/security-and-edge-hardening.adoc:577,590-596; do
   - QR-138 (LOW) [verdict: corrected] — The passthrough scenario and the container-image recipe instruct moving the terminated listener to 8444 without warning it must stay unpublished; the warning exists only on the developer page and the env-var reference — at doc/user/tls-scenarios.adoc:244-330; doc/user/container-image.adoc:180-231; doc/development/tls-edge.adoc:367-383; doc/user/environment-variable-overrides.adoc:112-115
   - QR-139 (LOW) — The threat model and the TLS note claim one shared host normalisation that also catches punycode, but there are three different normalisers and none handles punycode — at doc/security-threat-model.adoc:1092-1093,1000; doc/development/tls-edge.adoc:472-474; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/EdgeRules.java:~292 (equalsIgnoreCase); api-sheriff/src/main/java/de/cuioss/sheriff/gateway/pipeline/PassthroughHostGuardStage.java:89-99;  — state at 748f7a59: the threat model states that no IDNA handling exists (#767); `doc/development/tls-edge.adoc:472-474` still claims the shared normaliser that catches punycode.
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

- OBSERVED: QR-001 — A terminated-listener certificate reload rebuilds the TLS options from the bucket plus the quarkus client-auth value and never re-runs the gateway customizers, so a reload silently drops inbound mTLS, the TLS floor and the cipher allowlist — confirmed by the adversarial verification of the review at `1547a67d`; read at `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/tls/MtlsServerCustomizer.java` § `QR-001`
  - verdict: corroborated | checked_at: 748f7a59 | by: quality-report-2026-12/cleanup | rescoped: n/a | evidence: no reload handling in the package gateway/tls at 748f7a59
- OBSERVED: all 16 findings listed under Deliverables carry a verification verdict (confirmed, corrected, known or unsettled, flagged per item where not confirmed) recorded at `1547a67d` — read at `.plan/orchestrator/quality-report-2026-12/archive/quality-report/findings.adoc` § `QR-NNN` and `.plan/orchestrator/quality-report-2026-12/archive/quality-report/method-and-coverage.adoc`
  - verdict: corroborated | checked_at: 748f7a59 | by: quality-report-2026-12/cleanup | rescoped: n/a | evidence: 16 finding ids, each with an entry in the archived report; counted by a read-only leaf
- OBSERVED: `f77c0834` differs from `1547a67d` only by the eight report files, which have since been moved into this epic's `archive/quality-report/` — read at `git diff --stat 1547a67d f77c0834`
  - verdict: corroborated | checked_at: 748f7a59 | by: quality-report-2026-12/cleanup | rescoped: n/a | evidence: git diff --name-only 1547a67d f77c0834: 8 files under doc/quality-report/
- HYPOTHESIS: each finding still reproduces at the head the plan starts from — confirm/refute at the first file and symbol each finding names in its Deliverables line (verify-at-outline)
  - verdict: corroborated | checked_at: 748f7a59 | by: quality-report-2026-12/cleanup | rescoped: n/a | evidence: a read-only leaf read all 16 at 748f7a59: all reproduce, QR-137 and QR-139 in part (noted at the item), the cap-test item of QR-216 not re-derived; re-read by the orchestrator: QR-001, 024, 048, 139
- HYPOTHESIS: the recommendation recorded for each finding is the right fix — confirm/refute at `.plan/orchestrator/quality-report-2026-12/archive/quality-report/findings.adoc` § `QR-NNN` Recommendation against the implementing source (verify-at-outline)
  - verdict: unverifiable | checked_at: 748f7a59 | by: quality-report-2026-12/cleanup | rescoped: n/a | evidence: confirmed only by the fix and its test

## Expected Surface

- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/auth/JwksTrustProfileResolver.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/auth/RetryingJwksLoader.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/auth/TokenValidatorProducer.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/EdgeRules.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/GatewayEdgeRoute.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/admission/SourceGate.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/upstream/EgressClients.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/pipeline/BasicChecksStage.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/pipeline/OriginValidationStage.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/pipeline/PassthroughHostGuardStage.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/pipeline/SecurityHeadersStage.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/tls/DefaultTrustSourceAudit.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/tls/MtlsServerCustomizer.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/tls/PassthroughRelay.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/tls/ServerTlsDeclarationGate.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/tls/SniFrontListener.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/tls/TlsServerCustomizer.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/`
- OBSERVED: `doc/configuration/authentication-and-oidc.adoc`
- OBSERVED: `doc/configuration/security-and-edge-hardening.adoc`
- OBSERVED: `doc/configuration/tls-and-egress.adoc`
- OBSERVED: `doc/development/tls-edge.adoc`
- OBSERVED: `doc/security-threat-model.adoc`
- OBSERVED: `doc/user/anchors.adoc`
- OBSERVED: `doc/user/container-image.adoc`
- OBSERVED: `doc/user/environment-variable-overrides.adoc`
- OBSERVED: `doc/user/tls-edge.adoc`
- OBSERVED: `doc/user/tls-scenarios.adoc`
- HYPOTHESIS: `doc/LogMessages.adoc` [append]
- OBSERVED: `doc/adr/0063-An_unknown_key_id_triggers_one_bounded_JWKS_refresh_per_issuer_and_the_refresh_cadence_is_configurable.adoc`
- HYPOTHESIS: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/end/ResponseEnds.java`

## Dependencies and Sequencing

- Depends on: PLAN-10
- Overlaps with: other plans of this epic on `doc/security-threat-model.adoc` and `doc/LogMessages.adoc` (appends), and where named in the workstream charter.
- Adjacent to: QR-022, QR-023 and QR-040 (token validation) and the fifteen session findings in code Token Sheriff 0.9.11 replaces are owned by the epic `api-sheriff-tokensheriff-dedup` (PLAN-05 there), not by this epic.

## Hand-Off Command

```text
/land-spec .plan/orchestrator/quality-report-2026-12/plans/PLAN-04-tls-and-authentication.md
```

Append `effort=<level>` to name the effort. The queue row's lane is `runbook`.

## Write-Boundary

The plan implementing this spec touches only its own repository source and tests. It creates and edits
NO file under `.plan/orchestrator/` other than its own `inbox/{sender}-{seq}` message. The orchestrator
owns every other ledger write. The plan reports its outcome through its PR and its inbox message. See
`persona-plan-orchestrator/standards/orchestration-model.md` § Ledger Write-Boundary.
