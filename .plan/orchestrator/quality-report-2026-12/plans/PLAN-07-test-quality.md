# PLAN-07: Integration, benchmark and unit test quality

epic: quality-report-2026-12
workstream: WS-05

> Staged plan spec — one shippable unit of work, implemented through `/land-spec` (runbook lane).
> This spec is SELF-SUFFICIENT: the emitted command is a one-line pointer and carries no brief.
> The full text, proof and recommendation of every finding named below is in
> `.plan/orchestrator/quality-report-2026-12/archive/quality-report/findings.adoc` under the heading `=== QR-NNN` (the review reports, archived in this epic).
> See `persona-plan-orchestrator/standards/orchestration-model.md` for the tier and hand-off contract.

## Objective

Turn coverage-only tests into content tests: integration tests whose assertions an unreached upstream would also satisfy, missing negative cases, helpers that diverge silently, benchmarks that cannot reach their targets, and the contributor pages that describe the test corpus. No production code changes, with one exception: QR-050 is a product defect this plan carries, and its fix (the shutdown timeout and the page that states it) belongs here. Any other product defect a strengthened test exposes is reported, not fixed here.

Findings carried: 45 (3 MEDIUM, 33 LOW, 9 INFO). This is a deliberately large plan (plan profile `consolidating`, operator decision 2026-12-25): many findings of one code area are fixed in one pull request.

## Deliverables

1. **Integration tests: assertions that prove the request reached its target.** Fix every finding listed here, highest severity first; each fix carries the regression test named in the Standing Constraints.
   - QR-074 (LOW) — StubIdentityProviderRig's DPoP check skips (continue) any request with no proof, so it does not enforce what Keycloak enforces; a gateway that stopped sending the proof would pass — at integration-tests/src/test/java/de/cuioss/sheriff/gateway/integration/StubIdentityProviderRig.java:183-196, 1106-1131
   - QR-076 (LOW) — The invalid-config check calls the absence of 'Management interface listening on' a race-free proof that no listener opened, but Quarkus prints that line only in the end-of-boot banner — at integration-tests/scripts/verify-invalid-config-fails.sh:252-262
   - QR-078 (LOW) — ImageMetadataIT cannot catch a broken version-arg chain at PR time because the expected PR value is 'dev', which is also the Dockerfile default when the arg is not forwarded; ImageMetadataJfrIT runs in no CI lane — at integration-tests/src/test/java/de/cuioss/sheriff/gateway/integration/ImageMetadataIT.java:28-45; api-sheriff/src/main/docker/Dockerfile.native:34-35; .github/workflows/release.yml:439-447
   - QR-094 (LOW) — The jfr profile runs all ITs but builds api-sheriff:jfr, while OneOffGatewayContainers, ContainerHealthIT and NoCertificatePlainHttpOptInIT hard-code api-sheriff:distroless, which that lane never produces — at integration-tests/pom.xml:553-625; integration-tests/src/test/java/de/cuioss/sheriff/gateway/integration/OneOffGatewayContainers.java:108; ContainerHealthIT.java:64
   - QR-110 (LOW) — The 'no readable token' assertions on the sealed session cookie pass for a cookie that is not encrypted at all, because the token is base64url-re-encoded inside the frame — at integration-tests/src/test/java/de/cuioss/sheriff/gateway/integration/BffCookieSessionIT.java:130-163
   - QR-111 (LOW) — BffBackchannelLogoutIT's Javadoc calls four config pieces load-bearing negative controls, but removing backchannel.logout.session.required keeps the suite green via the destroyBySub fallback, and the suite proves no per-session scoping — at integration-tests/src/test/java/de/cuioss/sheriff/gateway/integration/BffBackchannelLogoutIT.java:41-57; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/logout/BackchannelLogoutReceiver.java:190-202
   - QR-113 (LOW) — The test realm accepts any redirect URI, web origin and post-logout redirect URI ('*') for all four browser clients, so the rig is more permissive than production guidance — at integration-tests/src/main/docker/keycloak/integration-realm.json:43-54,70-81,96-107,123-134
   - QR-114 (LOW) — The two tests that a tokenless gRPC call on a bearer route is refused assert only UNIMPLEMENTED, which an upstream-reached SecureEcho would also return, so they would pass with bearer validation removed — at integration-tests/src/test/java/de/cuioss/sheriff/gateway/integration/GrpcProxyIT.java:188-200; EnumerationOracleIT.java:346-368; integration-tests/src/main/docker/sheriff-config/endpoints/grpc.yaml:30
   - QR-115 (LOW) — Nothing fails the integration lane when it runs zero tests, although the POM comment records that 'Tests run: 0, BUILD SUCCESS' already happened — at integration-tests/pom.xml:300-312
   - QR-118 (LOW) — EnumerationDetectionIT reads one absolute observe-trips total and asserts >=1, so an earlier suite's trip on the shared stack satisfies it; the Javadoc claims it reads deltas — at integration-tests/src/test/java/de/cuioss/sheriff/gateway/integration/EnumerationDetectionIT.java:104,213-240
   - QR-167 (LOW) — No test sends a WebSocket upgrade without a session to the require:session WebSocket route; both tests use a live session — at integration-tests/src/test/java/de/cuioss/sheriff/gateway/integration/BffSessionWebSocketIT.java:102-138; integration-tests/src/main/docker/sheriff-config/endpoints/bff-session-websocket.yaml:1-4
   - QR-170 (LOW) — Rig config comments still promise a 401 where the gateway answers the unrouted 404 since ADR-0073, and the ITs assert 404 — at integration-tests/src/main/docker/sheriff-config/endpoints/websocket.yaml:34; integration-tests/src/main/docker/sheriff-config/endpoints/bff-scoped.yaml:36; WebSocketProxyIT.java:270-276; BffSessionFallbackIT.java:166
   - QR-171 (LOW) — Instance counts in compose, endpoint files and docs are stale: the stack has ~12 gateways, while comments say 'ALL SIX', 'ALL NINE', 'the five other', etc. — at integration-tests/src/main/docker/sheriff-config/endpoints/untrusted.yaml:18; integration-tests/src/main/docker/sheriff-config/endpoints/assets.yaml:25; integration-tests/docker-compose.yml
   - QR-172 (LOW) — Seven IT Javadocs hand-copy the list of host ports other one-off gateways use, and the lists are out of date against the machine-checked topology table — at integration-tests/src/test/java/de/cuioss/sheriff/gateway/integration/BffGeneratedKeysIT.java:185-191 (and six siblings); doc/development/integration-test-topology.adoc:639-660
   - QR-173 (LOW) — Comments name the wrong user of the refresh gateway, reference properties that do not exist, and give a wrong fixture count — at integration-tests/docker-compose.yml:667,927,1445; integration-tests/src/test/java/de/cuioss/sheriff/gateway/integration/BffTokenRefreshIT.java:252; api-sheriff/src/test/java/de/cuioss/sheriff/gateway/testsupport/EgressTrustProfiles.java:35-41
   - QR-174 (LOW) — Two integration token helpers exist with different scopes, although BearerValidationIT's helper claims to be the single one; the scope divergence decides 200 vs 403 insufficient_scope — at integration-tests/src/test/java/de/cuioss/sheriff/gateway/integration/BearerValidationIT.java:180,198; OneOffGatewayContainers.java:1490-1498
   - QR-179 (LOW) — The comparison lane cannot start as documented because api-sheriff-mtls and the APISIX overlay both publish host port 10444 — at integration-tests/docker-compose.apisix.yml:36; integration-tests/docker-compose.yml:580; benchmarks/README.adoc:571-573
   - QR-182 (LOW) — Comments in POM, compose, configuration and test files state counts, fallbacks and results that are no longer true — at integration-tests/pom.xml:334-371; .github/workflows/benchmark.yml:44; integration-tests/src/main/docker/sheriff-config/gateway.yaml:189-190; plus many more — state at 748f7a59: the count in `benchmark.yml:44` is corrected; the comment in `sheriff-config/gateway.yaml` is not.
   - QR-218 (INFO) — A log assertion in BffSessionScopeParityIT asserts an absolute refused-push record count above 0 on the shared primary log, so an earlier suite's refused push satisfies it — at integration-tests/src/test/java/de/cuioss/sheriff/gateway/integration/BffSessionScopeParityIT.java:336-341
   - QR-219 (INFO) — Two BffFapiControlsIT tests send requests straight to Keycloak and assert Keycloak refuses, so they prove the realm's behaviour, not the gateway's — at integration-tests/src/test/java/de/cuioss/sheriff/gateway/integration/BffFapiControlsIT.java:370-395 (assertFrontChannelRequestRefused) and the client-secret refusal test
   - QR-220 (INFO) — Several integration tests promise slightly more in their names than their assertions observe (e.g. '…without a dial' asserts only status/headers) — at integration-tests/src/test/java/de/cuioss/sheriff/gateway/integration/WebSocketProxyIT.java:331-368; UpstreamHostnameVerificationIT.java; MtlsHandshakeIT.java; HostSmuggleGuardIT.java; ContainerHealthIT.java; EnvironmentKeySpellingGuardTest.java:148
   - QR-236 (INFO) — bff-session.yaml says its Authorization entry pins mediated-bearer precedence, but the only IT sending a client Authorization uses the no-relay route — at integration-tests/src/main/docker/sheriff-config/endpoints/bff-session.yaml:14-20; integration-tests/src/test/java/de/cuioss/sheriff/gateway/integration/BffSessionMediationIT.java:156
   - QR-238 (INFO) — No integration test sends an over-cap body without a declared length; every over-cap IT declares Content-Length, so the mid-stream cap path is exercised only in unit tests — at integration-tests/src/test/java/de/cuioss/sheriff/gateway/integration/LargeBodyIT.java:72-86,186; doc/security-threat-model.adoc (GW-07 assertion)
   - QR-239 (INFO) — Test helper code is repeated across the wiring tests, and BenchmarkScriptConfigContractTest re-implements RouteTableBuilder's ordering instead of calling it — at integration-tests/src/test/java/de/cuioss/sheriff/gateway/integration/BenchmarkScriptConfigContractTest.java:157-164; MtlsLaneSelectionContractTest.java; the *WiringTest.java set
   - Skills: pm-dev-java:junit-integration, pm-dev-java:junit-core
   - Persona: integration-tester
2. **Benchmarks and k6 scripts.** Fix every finding listed here, highest severity first; each fix carries the regression test named in the Standing Constraints.
   - QR-075 (LOW) — The http2 benchmark baseline (proxied_static/unauth) pins no protocol and runs over TLS, so k6 negotiates h2 for it too; the published http2-vs-unauth delta does not isolate protocol effect — at benchmarks/src/main/resources/k6-scripts/{http2.js,proxied_static.js,lib/target.js:52}; benchmarks/README.adoc:68-71
   - QR-077 (LOW) — A benchmark metric that k6 did not measure is written as 0 for requests_per_second and error_rate, contrary to the README's 'n/a, never 0' — at benchmarks/src/main/resources/k6-scripts/lib/summary.js:78-84,135-141; benchmarks/src/main/java/de/cuioss/sheriff/gateway/k6/benchmark/K6BenchmarkConverter.java:179,209
   - QR-095 (LOW) — The benchmark README says a different context path needs only the variable, but MANAGEMENT_ROOT_PATH/HTTP_ROOT_PATH are passed to no k6 service; and target.js mis-describes api-sheriff-passthrough-empty as an L4 relay — at benchmarks/README.adoc:142-150; integration-tests/docker-compose.yml:1674-1678; benchmarks/src/main/resources/k6-scripts/lib/target.js:40
   - QR-096 (LOW) — The k6 converter catches only JsonSyntaxException/IllegalStateException, so a JSON-null requests_per_second or a non-object latency_ms throws an uncaught runtime exception, and a skipped file leaves a green build — at benchmarks/src/main/java/de/cuioss/sheriff/gateway/k6/benchmark/K6BenchmarkConverter.java:177-209
   - QR-117 (LOW) — The gRPC and WebSocket benchmark scripts miss some failures: a throwing connect/lost connection and an error-free early socket close go uncounted — at benchmarks/src/main/resources/k6-scripts/grpc_unary.js:60-70; websocket_echo.js:74-88
   - QR-180 (LOW) — session_mediated.js is described as 'ready but unclaimed', but its issuer/redirect use localhost, unreachable as Keycloak from inside the k6 container — at benchmarks/README.adoc:238-245; benchmarks/src/main/resources/k6-scripts/session_mediated.js; integration-tests/src/main/docker/sheriff-config/gateway.yaml:233
   - QR-181 (LOW) — The benchmark README says no plain-HTTP surface remains in the stack, but api-sheriff-plain-mgmt (19005), api-sheriff-no-certificate (10453) and Prometheus (9090) are plain HTTP — at benchmarks/README.adoc:156-157; integration-tests/docker-compose.yml:928,1132,1629
   - QR-240 (INFO) — Minor points in benchmark tooling and committed certificates: result dirs are not cleaned and only one committed certificate has an expiry guard — at benchmarks/scripts/run-comparison.sh:123; integration-tests/src/main/docker/certificates/localhost.crt
   - Skills: none
   - Persona: integration-tester
3. **Demo client and Playwright suite.** Fix every finding listed here, highest severity first; each fix carries the regression test named in the Standing Constraints.
   - QR-168 (LOW) — Integrators are told the gateway has no directory index, but DirectoryAssetSource supports index and fallback and the assets-spa route uses them — at demo-client/doc/integration-sample.adoc:367-372; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/asset/DirectoryAssetSource.java:65-68,128-129; integration-tests/src/main/docker/sheriff-config/endpoints/assets.yaml:67-75
   - QR-175 (LOW) — The integration sample states mode-agnostically that no logout failure leaves the local session usable, then ten lines later says a copied cookie in cookie mode stays valid — at demo-client/doc/integration-sample.adoc:~430 against ~442
   - QR-176 (LOW) — demo-client documentation and build comments lag the suite: the cookie-budget spec is called 'Two legs' but has three, and other comments and a Keycloak URL are stale — at demo-client/doc/playwright-suite.adoc:335; demo-client/tests/05-cookie-size-budget.spec.js; demo-client/pom.xml; demo-client/scripts/start-dev-environment.sh
   - QR-217 (INFO) — The Playwright 'did not redirect' assertions cannot fail because the fixture fetches with redirect:'manual' — at demo-client/tests/01-anonymous-contract.spec.js:38-39; demo-client/fixtures/test-fixtures.js:58-77
   - Skills: pm-dev-frontend:javascript, pm-dev-frontend:jest-testing
   - Persona: integration-tester
4. **Unit tests, helpers and the test-corpus contributor pages.** Fix every finding listed here, highest severity first; each fix carries the regression test named in the Standing Constraints.
   - QR-050 (MEDIUM) — The documented graceful drain does not protect in-flight requests: SIGTERM cuts them because no quarkus.shutdown.timeout is set and drain() only polls an in-flight counter after the HTTP listener closes — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/GatewayEdgeRoute.java:586-596; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/admission/EdgeAdmission.java:338-356; doc/user/edge-security.adoc:812-815 — state at 748f7a59: #763 ordered the shutdown observers (drain at priority 1000); no `quarkus.shutdown.timeout` and no `stop_grace_period` is set, and the operator page still names a Quarkus default that does not exist.
   - QR-058 (MEDIUM) — No test presents an expired or RS256->HS256-confused token to a bearer route or the produced validator, although the threat model's BFF-06 assertion lists both as rejected and marks the control COVERED — at doc/security-threat-model.adoc:3130-3132; api-sheriff/src/test/java/de/cuioss/sheriff/gateway/auth/{TokenValidatorProducerTest,AuthenticationStageTest}.java; integration-tests/src/test/java/de/cuioss/sheriff/gateway/integration/{BearerValidationIT,EnumerationOracleIT}.java
   - QR-059 (MEDIUM) — The GW-03 FramingGate test covers only two of the nine protected header names, so the threat model's own example (Connection: X-Forwarded-For -> 400) is not pinned — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/pipeline/FramingGate.java:80-83 (PROTECTED_HEADERS); api-sheriff/src/test/java/de/cuioss/sheriff/gateway/pipeline/FramingGateTest.java:121, 135, 252; doc/security-threat-model.adoc:796-798
   - QR-112 (LOW) — The test-corpus-integrity open work list holds but misses same-kind tests, and the epic ledger quotes '8 rows / 9 methods' for a list that has 3 rows — at doc/development/test-corpus-integrity.adoc:280-297; .plan/orchestrator/api-sheriff-0-3-0/epic.md:105-106
   - QR-116 (LOW) — Several COVERED rows of the declared-limit note do not meet its own 'at its boundary with a matched positive control' definition — at doc/development/declared-limit-assertion-coverage.adoc:569,586-597; integration-tests/src/test/java/de/cuioss/sheriff/gateway/integration/LargeBodyIT.java:100,110,133-154
   - QR-169 (LOW) — cookie-deliverability-blindness.adoc no longer matches the tests it inventories: BffCookieSessionIT has seven tests not six, and a Playwright spec does sum the cookie bytes — at doc/development/cookie-deliverability-blindness.adoc:91,341; integration-tests/src/test/java/de/cuioss/sheriff/gateway/integration/BffCookieSessionIT.java; demo-client/tests/05-cookie-size-budget.spec.js
   - QR-177 (LOW) — The declared-limit note lists G8 (ALPN h2 negotiation) as an open GAP 'asserts no protocol', but http2.js asserts r.proto and several ITs negotiate h2 by ALPN — at doc/development/declared-limit-assertion-coverage.adoc:1071-1075; benchmarks/src/main/resources/k6-scripts/http2.js:43
   - QR-178 (LOW) — Several file:line citations in the declared-limit note point four lines too early (csrf.trusted_origins cited base:336, actual 340) — at doc/development/declared-limit-assertion-coverage.adoc:642 (and 805,899,1078,1101); integration-tests/src/main/docker/sheriff-config/gateway.yaml:340
   - QR-237 (INFO) — Smaller items in helpers and fixtures, including a test-log read without List.copyOf against the CLAUDE.md rule and an untested testsupport helper — at api-sheriff/src/test/java/de/cuioss/sheriff/gateway/bff/refresh/TokenRefreshCoordinatorTest.java:3587; api-sheriff/src/test/java/de/cuioss/sheriff/gateway/testsupport/ClosingTokenValidators.java; BffKeycloakLoginFlow.java
   - Skills: pm-dev-java:junit-core, pm-dev-java-cui:cui-testing, pm-documents:ref-asciidoc, pm-documents:ref-documentation
   - Persona: module-tester
5. Residue of the PLAN-06 landing (#763, 3c7a194d): statements the change left untrue. (a) doc/security-threat-model.adoc GW-10 cites ContainerRecipeContractTest for the image recipes and the compose sample publishing the management port on loopback; the test reads README.adoc and the AsciiDoc documents under doc/ only, so a compose file that publishes the port on every interface turns no test red. Make the test read deployment/compose-sample/docker-compose.yml (and say what it does for integration-tests/docker-compose.yml, whose management ports are published on every interface), or correct the sentence. (b) The comment above quarkus.micrometer.binder.http-server.enabled=false in api-sheriff/src/main/resources/application.properties says nothing is lost; by the reading of the landing the key also removes the Quarkus connection, active-request and byte meters of the HTTP server, which no sheriff_* meter replaces. Confirm that by a run before building on it, then state what is lost in the comment and in doc/architecture/observability-and-errors.adoc (comment and page only, no change of behaviour). (c) QR-213 remainder: integration-tests/docker-compose.yml still says the HTTPS management ports are 19000-19004 and 19006-19009 in six comments, while 19010 and 19011 are HTTPS too. (d) QR-210 remainder: doc/development/integration-test-topology.adoc says a later JWKS failure never takes readiness DOWN and omits jwks.max_staleness_seconds.
   - Skills: pm-dev-java:junit-core, pm-documents:ref-asciidoc
   - Persona: module-tester
6. Gate churn (operator decision of 2026-12-29, handle-open item 2): every verify -Ppre-commit run rewrites files the branch did not change, 450 to 480 files in the lanes of PLAN-01 and PLAN-05 about 138 in the lanes of PLAN-06 and PLAN-08 and 169 in the lane of PLAN-02 (the form of static imports too), with the signature doc/development/build-gate-discipline.adoc records for 2026-12-01 (one blank line deleted inside the import block; fixed then by the whitespace-only pass #682). HYPOTHESIS, confirm by a run before the fix: the drift is the same import-order drift. Measure the dirty set of one gate run on a clean main, find out how the double blank lines re-entered the committed sources (unchecked guess of the orchestrator: the parent update of #758) and close that way in if it is in this repository. Then commit the formatter pass as a whitespace-only commit of its own, apart from every other deliverable, as its own pull request: 433 of 750 Java files carried the double blank line at 748f7a59 (a count of the text, not a gate run), far over the 100 files the reviewer takes and the 150 of the Standing Constraints, which do not apply to that whitespace-only pull request, and record the measurement in build-gate-discipline.adoc.
   - Skills: pm-dev-java:junit-core, pm-documents:ref-asciidoc
   - Persona: module-tester

**Done when:**

- Every strengthened test fails when the behaviour it names is removed (shown once per test in the pull request description by a named mutation), and passes at the head.
- A product defect that a strengthened test exposes is filed in the landing message with the test that shows it; the test is kept and marked, never weakened.
- `verify -Ppre-commit` and `verify` are green through the executor, and the tree carries no unattributed gate churn.
- The pull request's open Sonar read at the head lists zero new-code issues and zero hotspots left to review, with the rules left open named. A failed read is recorded as `unknown`, never as `0`.
- The landing message lists every finding id of this spec with one of: fixed (commit), not reproducible (evidence), deferred (reason and owner).
- For deliverable 5: the GW-10 sentence names only what a test reads, shown by a test that fails when the compose sample publishes port 9000 without a loopback address, or by the corrected sentence; the comment and the page on the switched-off binder state what a run showed to be lost; a search of integration-tests/docker-compose.yml for 19006-19009 and of doc/ for readiness texts that omit jwks.max_staleness_seconds finds no further place.
- Deliverable 6: a verify -Ppre-commit run on the committed tree exits 0 and leaves git status --porcelain empty; the formatter pass is one commit whose diff is empty under git diff -w; build-gate-discipline.adoc carries the measured dirty set (file count and kind) before and after and names how the drift re-entered, or states that this was not established and what was tried.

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

- OBSERVED: all 45 findings listed under Deliverables carry a verification verdict (confirmed, corrected, known or unsettled, flagged per item where not confirmed) recorded at `1547a67d` — read at `.plan/orchestrator/quality-report-2026-12/archive/quality-report/findings.adoc` § `QR-NNN` and `.plan/orchestrator/quality-report-2026-12/archive/quality-report/method-and-coverage.adoc`
  - verdict: corroborated | checked_at: 748f7a59 | by: quality-report-2026-12/cleanup | rescoped: n/a | evidence: 45 finding ids, each with an entry in the archived report; counted by a read-only leaf
- OBSERVED: `f77c0834` differs from `1547a67d` only by the eight report files, which have since been moved into this epic's `archive/quality-report/` — read at `git diff --stat 1547a67d f77c0834`
  - verdict: corroborated | checked_at: 748f7a59 | by: quality-report-2026-12/cleanup | rescoped: n/a | evidence: git diff --name-only 1547a67d f77c0834: 8 files under doc/quality-report/
- HYPOTHESIS: each finding still reproduces at the head the plan starts from — confirm/refute at the first file and symbol each finding names in its Deliverables line (verify-at-outline)
  - verdict: corroborated | checked_at: 748f7a59 | by: quality-report-2026-12/cleanup | rescoped: n/a | evidence: a read-only leaf read all 45 at 748f7a59 at the first cited site: all reproduce, QR-182 in part, two halves of QR-112 and the run-time half of QR-111 not checked; re-read by the orchestrator: QR-050, 074, 076, 078
- HYPOTHESIS: the recommendation recorded for each finding is the right fix — confirm/refute at `.plan/orchestrator/quality-report-2026-12/archive/quality-report/findings.adoc` § `QR-NNN` Recommendation against the implementing source (verify-at-outline)
  - verdict: unverifiable | checked_at: 748f7a59 | by: quality-report-2026-12/cleanup | rescoped: n/a | evidence: confirmed only by the fix and its test

## Expected Surface

- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/asset/DirectoryAssetSourceTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/auth/`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/bff/logout/BackchannelLogoutReceiverTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/bff/refresh/TokenRefreshCoordinatorTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/edge/GatewayEdgeRouteTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/edge/admission/EdgeAdmissionTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/pipeline/FramingGateTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/testsupport/ClosingTokenValidators.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/testsupport/EgressTrustProfiles.java`
- OBSERVED: `benchmarks/README.adoc`
- OBSERVED: `benchmarks/scripts/run-comparison.sh`
- OBSERVED: `benchmarks/src/main/resources/k6-scripts/`
- OBSERVED: `benchmarks/src/test/java/de/cuioss/sheriff/gateway/k6/benchmark/K6BenchmarkConverterTest.java`
- OBSERVED: `demo-client/doc/integration-sample.adoc`
- OBSERVED: `demo-client/doc/playwright-suite.adoc`
- OBSERVED: `demo-client/fixtures/test-fixtures.js`
- OBSERVED: `demo-client/pom.xml`
- OBSERVED: `demo-client/scripts/start-dev-environment.sh`
- OBSERVED: `demo-client/tests/01-anonymous-contract.spec.js`
- OBSERVED: `demo-client/tests/05-cookie-size-budget.spec.js`
- OBSERVED: `doc/development/cookie-deliverability-blindness.adoc`
- OBSERVED: `doc/development/declared-limit-assertion-coverage.adoc`
- OBSERVED: `doc/development/integration-test-topology.adoc`
- OBSERVED: `doc/development/test-corpus-integrity.adoc`
- OBSERVED: `doc/security-threat-model.adoc`
- OBSERVED: `doc/user/edge-security.adoc`
- OBSERVED: `integration-tests/docker-compose.apisix.yml`
- OBSERVED: `integration-tests/docker-compose.yml`
- OBSERVED: `integration-tests/pom.xml`
- OBSERVED: `integration-tests/scripts/verify-invalid-config-fails.sh`
- OBSERVED: `integration-tests/src/main/docker/certificates/localhost.crt`
- OBSERVED: `integration-tests/src/main/docker/keycloak/integration-realm.json`
- OBSERVED: `integration-tests/src/main/docker/sheriff-config/endpoints/assets.yaml`
- OBSERVED: `integration-tests/src/main/docker/sheriff-config/endpoints/bff-scoped.yaml`
- OBSERVED: `integration-tests/src/main/docker/sheriff-config/endpoints/bff-session-websocket.yaml`
- OBSERVED: `integration-tests/src/main/docker/sheriff-config/endpoints/bff-session.yaml`
- OBSERVED: `integration-tests/src/main/docker/sheriff-config/endpoints/grpc.yaml`
- OBSERVED: `integration-tests/src/main/docker/sheriff-config/endpoints/untrusted.yaml`
- OBSERVED: `integration-tests/src/main/docker/sheriff-config/endpoints/websocket.yaml`
- OBSERVED: `integration-tests/src/main/docker/sheriff-config/gateway.yaml`
- OBSERVED: `integration-tests/src/test/java/de/cuioss/sheriff/gateway/integration/`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/quarkus/ContainerRecipeContractTest.java`
- OBSERVED: `api-sheriff/src/main/resources/application.properties` [append]
- OBSERVED: `doc/architecture/observability-and-errors.adoc` [append]
- OBSERVED: `deployment/compose-sample/docker-compose.yml`
- OBSERVED: `doc/development/build-gate-discipline.adoc` [append]
- OBSERVED: `api-sheriff/src/main/java/`
- OBSERVED: `api-sheriff/src/test/java/`
- OBSERVED: `integration-tests/src/`
- OBSERVED: `benchmarks/src/`
- HYPOTHESIS: `doc/adr/0027-The_token-validation_extensions_unqualified_beans_are_excluded_not_accommodated.adoc`
- HYPOTHESIS: `.github/workflows/maven.yml`

## Dependencies and Sequencing

- Depends on: PLAN-10
- Overlaps with: other plans of this epic on `doc/security-threat-model.adoc` and `doc/LogMessages.adoc` (appends), and where named in the workstream charter.
- Adjacent to: QR-022, QR-023 and QR-040 (token validation) and the fifteen session findings in code Token Sheriff 0.9.11 replaces are owned by the epic `api-sheriff-tokensheriff-dedup` (PLAN-05 there), not by this epic.

## Hand-Off Command

```text
/land-spec .plan/orchestrator/quality-report-2026-12/plans/PLAN-07-test-quality.md
```

Append `effort=<level>` to name the effort. The queue row's lane is `runbook`.

## Write-Boundary

The plan implementing this spec touches only its own repository source and tests. It creates and edits
NO file under `.plan/orchestrator/` other than its own `inbox/{sender}-{seq}` message. The orchestrator
owns every other ledger write. The plan reports its outcome through its PR and its inbox message. See
`persona-plan-orchestrator/standards/orchestration-model.md` § Ledger Write-Boundary.
