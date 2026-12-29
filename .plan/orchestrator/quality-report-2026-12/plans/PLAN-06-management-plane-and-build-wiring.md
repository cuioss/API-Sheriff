# PLAN-06: Management plane, metrics, image and build wiring

epic: quality-report-2026-12
workstream: WS-04

> Staged plan spec — one shippable unit of work, implemented through `/land-spec` (runbook lane).
> This spec is SELF-SUFFICIENT: the emitted command is a one-line pointer and carries no brief.
> The full text, proof and recommendation of every finding named below is in
> `.plan/orchestrator/quality-report-2026-12/archive/quality-report/findings.adoc` under the heading `=== QR-NNN` (the review reports, archived in this epic).
> See `persona-plan-orchestrator/standards/orchestration-model.md` for the tier and hand-off contract.

## Objective

Harden what the gateway exposes and ships outside the request path: the unauthenticated management port that publishes raw request paths, query strings and the security posture, the missing meters for refused requests, the native-image and Dockerfile wiring, the published build parent, and the CI workflow statements and scopes.

Findings carried: 17 (1 HIGH, 5 MEDIUM, 9 LOW, 2 INFO). This is a deliberately large plan (plan profile `consolidating`, operator decision 2026-12-25): many findings of one code area are fixed in one pull request.

## Deliverables

1. **Management port exposure, metrics labels and readiness disclosure.** Fix every finding listed here, highest severity first; each fix carries the regression test named in the Standing Constraints.
   - QR-010 (HIGH) — The always-on Quarkus http.server.requests meter publishes the raw request path and full query string as the `uri` label on the unauthenticated management port — at api-sheriff/src/main/resources/application.properties (no quarkus.micrometer.* key); doc/architecture/observability-and-errors.adoc:407-410; doc/adr/0088-...adoc:21-22
   - QR-027 (MEDIUM) — The container-image and context-path recipes publish the unauthenticated management port on every host interface without a warning — at doc/user/container-image.adoc:199, 219; doc/user/context-path.adoc:285; against README.adoc:144, 161-163 and deployment/compose-sample/docker-compose.yml:204-210
   - QR-067 (MEDIUM) — Requests refused by the admission cap (503) are counted by no sheriff_* meter and logged nowhere; the source-gate 429 is in sheriff_errors_total but not sheriff_requests_total — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/GatewayEdgeRoute.java:615-618,640-658; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/quarkus/SheriffMetrics.java (recordError Javadoc ~309-320); doc/adr/0088-...adoc:21
   - QR-068 (MEDIUM) — The native builder image is pinned by a mutable tag while every other release input is pinned by digest or SHA — at api-sheriff/src/main/resources/application.properties:346; api-sheriff/pom.xml (native profile, container-build=true); api-sheriff/src/main/docker/Dockerfile.native:28
   - NEW-A-01 (LOW) — The unauthenticated management plane discloses the gateway's security posture and exact runtime fingerprint by default, independent of any secret-in-URL — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/quarkus/GatewayReadinessCheck.java:215-291 (health data); api-sheriff/src/main/resources/application.properties:215 (quarkus.management.enabled=true, unauthenticated) + :379-390 (Micrometer JVM/process binders kept); the always-on /q/metrics JVM bi
   - QR-083 (LOW) — The native resource-include globs would bake any .p12/.crt/.key on the classpath into the image, contradicting the 'bakes in no certificates' guarantee — at api-sheriff/src/main/resources/application.properties:343; inherited via build-parent/pom.xml; doc/user/container-image.adoc:179
   - QR-210 (LOW) — Two texts say readiness stays UP through any later refresh failure, omitting that jwks.max_staleness_seconds takes it DOWN — at api-sheriff/src/main/resources/application.properties:420-424; doc/architecture/observability-and-errors.adoc:387
   - QR-214 (LOW) — Two smaller statements do not match the code — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/quarkus/ConfigProducer.java:67 against :268; doc/adr/0001-...adoc:29
   - QR-247 (INFO) — Dockerfile.native uses the non-numeric `USER nonroot`, which Kubernetes runAsNonRoot rejects, and the image guide does not mention it — at api-sheriff/src/main/docker/Dockerfile.native:70; doc/user/container-image.adoc
   - Skills: pm-dev-java:java-core, pm-dev-java:java-quarkus, pm-dev-java:java-security, pm-dev-java-cui:cui-logging
   - Persona: security-expert
2. **Native image, Dockerfile, build parent and compose sample.** Fix every finding listed here, highest severity first; each fix carries the regression test named in the Standing Constraints.
   - QR-046 (MEDIUM) — A project inheriting api-sheriff-build-parent that runs `mvn deploy` publishes to Maven Central via the inherited central-publishing plugin, and the guide does not warn consumers — at build-parent/pom.xml:135-149; doc/user/downstream-parent.adoc:234-254; de.cuioss:cui-parent-pom:2.2.0 pom (grandparent) lines 439-447, 638-640
   - QR-084 (LOW) — An unknown value for compose-sample.variant silently runs the base variant and reports success — at deployment/pom.xml:268-275
   - QR-213 (LOW) — Several build and CI comments present outdated measurements as current facts — at pom.xml:7,104-106; api-sheriff/pom.xml:45; .github/workflows/release.yml:158; .github/workflows/benchmark.yml:44; integration-tests/docker-compose.yml
   - Skills: pm-dev-oci:oci-standards, pm-dev-oci:oci-security, pm-dev-java:java-quarkus
   - Persona: implementer
3. **Shutdown ordering and architecture tests.** Fix every finding listed here, highest severity first; each fix carries the regression test named in the Standing Constraints.
   - QR-056 (MEDIUM) — With tls.passthrough_sni set, the two shutdown observers carry no @Priority, so the front listener and its relay client may close before the graceful drain finishes, cutting in-flight passthrough requests — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/tls/TlsEdgeProducer.java:342-349; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/GatewayEdgeRoute.java:594-596; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/admission/EdgeAdmission.java (drain)
   - QR-124 (LOW) — Four architecture test rules have coverage gaps their Javadoc does not state — at api-sheriff/src/test/java/de/cuioss/sheriff/gateway/arch/NoStoredOptionalArchTest.java:86-98; EgressTlsPostureArchTest.java:79,136-175; EdgeSubPackageArchTest.java:204-205; LoopbackEphemeralBindArchTest.java
   - Skills: pm-dev-java:java-core, pm-dev-java:java-quarkus, pm-dev-java:java-security, pm-dev-java:junit-core, pm-dev-java-cui:cui-testing
   - Persona: implementer
4. **CI workflows and build comments.** Fix every finding listed here, highest severity first; each fix carries the regression test named in the Standing Constraints.
   - QR-211 (LOW) — benchmark.yml mints the release App token before the build and scopes it to this repository as well as the publish target — at .github/workflows/benchmark.yml:79-85
   - QR-212 (LOW) — config-validation.yml env values are hand-copied from compose files that the workflow's paths filter does not watch — at .github/workflows/config-validation.yml:65-85 (paths), 231-260 (env); integration-tests/docker-compose.yml:466,472,609,689
   - QR-248 (INFO) — Four workflow settings widen what a compromised dependency could do; no concrete defect shown — at .github/workflows/claude.yml:29,50,58; .github/project.yml:20; .github/workflows/release.yml:241,883,1428 (egress-policy audit), no concurrency group
   - Skills: none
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

- OBSERVED: QR-010 — The always-on Quarkus http.server.requests meter publishes the raw request path and full query string as the `uri` label on the unauthenticated management port — confirmed by the adversarial verification of the review at `1547a67d`; read at `api-sheriff/src/main/resources/application.properties` § `QR-010`
  - verdict: corroborated | checked_at: d55b4f9d | by: quality-report-2026-12/cleanup | rescoped: n/a | evidence: archive/quality-report/findings.adoc § QR-010 carries Verdict Confirmed; that it still reproduces at the head is the HYPOTHESIS claim of this spec
- OBSERVED: all 17 findings listed under Deliverables carry a verification verdict (confirmed, corrected, known or unsettled, flagged per item where not confirmed) recorded at `1547a67d` — read at `.plan/orchestrator/quality-report-2026-12/archive/quality-report/findings.adoc` § `QR-NNN` and `.plan/orchestrator/quality-report-2026-12/archive/quality-report/method-and-coverage.adoc`
  - verdict: corroborated | checked_at: d55b4f9d | by: quality-report-2026-12/cleanup | rescoped: n/a | evidence: 17 finding ids under Deliverables (claim: 17); each has an entry in archive/quality-report/findings.adoc, whose header records every item as verified (missing: none)
- OBSERVED: `f77c0834` differs from `1547a67d` only by the eight report files, which have since been moved into this epic's `archive/quality-report/` — read at `git diff --stat 1547a67d f77c0834`
  - verdict: corroborated | checked_at: d55b4f9d | by: quality-report-2026-12/cleanup | rescoped: n/a | evidence: git diff --stat 1547a67d f77c0834: 8 files, all under doc/quality-report/
- HYPOTHESIS: each finding still reproduces at the head the plan starts from — confirm/refute at the first file and symbol each finding names in its Deliverables line (verify-at-outline)
  - verdict: unverifiable | checked_at: d55b4f9d | by: quality-report-2026-12/cleanup | rescoped: n/a | evidence: not read finding by finding; 7 of 25 files cited under Deliverables changed between f77c0834 and d55b4f9d (#758, #760, #761): benchmark.yml, config-validation.yml, release.yml, GatewayEdgeRoute.java, EdgeAdmission.java, observability-and-errors.adoc, docker-compose.yml; the lane confirms each finding before it builds on it
- HYPOTHESIS: the recommendation recorded for each finding is the right fix — confirm/refute at `.plan/orchestrator/quality-report-2026-12/archive/quality-report/findings.adoc` § `QR-NNN` Recommendation against the implementing source (verify-at-outline)
  - verdict: unverifiable | checked_at: d55b4f9d | by: quality-report-2026-12/cleanup | rescoped: n/a | evidence: a recommendation is confirmed by the fix and its test, which the plan writes; nothing to read before

## Expected Surface

- OBSERVED: `.github/project.yml`
- OBSERVED: `.github/workflows/benchmark.yml`
- OBSERVED: `.github/workflows/claude.yml`
- OBSERVED: `.github/workflows/config-validation.yml`
- OBSERVED: `.github/workflows/release.yml`
- OBSERVED: `README.adoc`
- OBSERVED: `api-sheriff/pom.xml`
- OBSERVED: `api-sheriff/src/main/docker/Dockerfile.native`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/GatewayEdgeRoute.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/admission/EdgeAdmission.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/quarkus/ConfigProducer.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/quarkus/GatewayReadinessCheck.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/quarkus/SheriffMetrics.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/tls/TlsEdgeProducer.java`
- OBSERVED: `api-sheriff/src/main/resources/application.properties`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/arch/NoStoredOptionalArchTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/edge/GatewayEdgeRouteTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/edge/admission/EdgeAdmissionTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/quarkus/ConfigProducerTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/quarkus/GatewayReadinessCheckTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/quarkus/SheriffMetricsTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/tls/TlsEdgeProducerTest.java`
- OBSERVED: `build-parent/pom.xml`
- OBSERVED: `deployment/compose-sample/docker-compose.yml`
- OBSERVED: `deployment/pom.xml`
- OBSERVED: `doc/architecture/observability-and-errors.adoc`
- OBSERVED: `doc/user/container-image.adoc`
- OBSERVED: `doc/user/context-path.adoc`
- OBSERVED: `doc/user/downstream-parent.adoc`
- OBSERVED: `integration-tests/docker-compose.yml`
- OBSERVED: `pom.xml`
- HYPOTHESIS: `doc/LogMessages.adoc` [append]
- HYPOTHESIS: `doc/security-threat-model.adoc` [append]

## Dependencies and Sequencing

- Depends on: PLAN-10
- Overlaps with: other plans of this epic on `doc/security-threat-model.adoc` and `doc/LogMessages.adoc` (appends), and where named in the workstream charter.
- Adjacent to: QR-022, QR-023 and QR-040 (token validation) and the fifteen session findings in code Token Sheriff 0.9.11 replaces are owned by the epic `api-sheriff-tokensheriff-dedup` (PLAN-05 there), not by this epic.

## Hand-Off Command

```text
/land-spec .plan/orchestrator/quality-report-2026-12/plans/PLAN-06-management-plane-and-build-wiring.md
```

Append `effort=<level>` to name the effort. The queue row's lane is `runbook`.

## Write-Boundary

The plan implementing this spec touches only its own repository source and tests. It creates and edits
NO file under `.plan/orchestrator/` other than its own `inbox/{sender}-{seq}` message. The orchestrator
owns every other ledger write. The plan reports its outcome through its PR and its inbox message. See
`persona-plan-orchestrator/standards/orchestration-model.md` § Ledger Write-Boundary.
