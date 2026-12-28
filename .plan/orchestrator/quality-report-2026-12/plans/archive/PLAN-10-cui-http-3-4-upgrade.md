# PLAN-10: Land the cui-http 3.4 upgrade and its path-parameter rule

epic: quality-report-2026-12
workstream: WS-01

> Staged plan spec — one shippable unit of work, implemented through `/land-spec` (runbook lane).
> This spec is SELF-SUFFICIENT: the emitted command is a one-line pointer and carries no brief.
> The full text, proof and recommendation of every finding named below is in
> `.plan/orchestrator/quality-report-2026-12/archive/quality-report/findings.adoc` (the review reports, archived in this epic):
> QR-003 under `=== QR-003`, QR-188 and QR-194 as rows of the LOW table.
> See `persona-plan-orchestrator/standards/orchestration-model.md` for the tier and hand-off contract.

## Objective

Bring cui-http 3.4 into the gateway and make the gateway state and enforce the behaviour it brings. Pull request #757 (`cui-quarkus-parent` 2.3.0 to 2.3.1, which changes nothing but cui-http 3.3 to 3.4) is blocked by failing unit tests. The failures are the library's new rule at work: a `;` in a URL path, literal or as `%3B`, is refused with `MATRIX_PARAMETER_DETECTED`. That rule closes QR-003 under `strict` and `paranoid`. Under `lenient` the library admits the `;`, and by operator decision the gateway does the same. This plan takes the upgrade, lets each profile answer as its cui-http preset does, documents what admitting a `;` means for route authorisation, repairs the places that copy or restate the old library contract, and brings the configuration reference, user guides, threat model and ADRs to the new behaviour. It runs FIRST in this epic; every other plan builds on it.

Findings carried: 3 (1 HIGH, 2 LOW), moved here from PLAN-09: QR-003, QR-188, QR-194.

## Deliverables

1. **The upgrade, with the complete list of what it breaks.** Set `cui-quarkus-parent` to 2.3.1 in the root `pom.xml` on this plan's own branch. Then establish every failure before fixing any: the red CI of #757 shows only the first of three surefire executions (see Claim Labels), so run the module tests once with `-Dmaven.test.failure.ignore=true` and record the full list in the landing message. Fix each failure at its cause:
   - `SecurityConfigurations.builderSeededFrom` copies the library record field by field and does not copy the new `allowPathParameters`. Every configuration derived from `lenient` therefore silently flips it: a `lenient` route that declares any limit, the cookie and `Authorization` carve-outs, and the `allow_extended_ascii` override. Copy the component and correct the Javadoc count ("the other twenty-eight").
   - `GatewayEdgeRouteTest` counts the record components by hand (29) and round-trips each preset. Bring the count to 30; the `LENIENT` round trip is what proves the new component is copied.
   - Skills: pm-dev-java:java-core, pm-dev-java:junit-core, pm-dev-java-cui:cui-http, pm-dev-java-cui:cui-testing
   - Persona: implementer
2. **A `;` in a path follows the profile, as in cui-http (QR-003, HIGH).** Operator decision, 2026-12-27: `lenient` admits a path parameter, as `SecurityConfiguration.lenient()` does. Today the gateway refuses a literal `;` under every profile and lets `%3B` through under every profile. Afterwards both spellings get one answer, and the profile gives it.
   - Remove the `;` branch of `CanonicalPathGuard`, for every profile: the pipeline that runs directly before it owns the decision. Keep its `%2f` and `%5c` branches, because `lenient` still admits those in the library. `SecurityProfile.LENIENT.preset()` stays the unmodified library preset. Add no configuration key.
   - The resulting rule, to be tested and documented as such: the pre-route check applies the GATEWAY-WIDE profile, so a `;` passes only where `security_defaults.profile` is `lenient`. A route's own `lenient` on a `strict` gateway admits nothing. On a `lenient` gateway a route that declares `strict` or `paranoid` refuses the `;` after route selection; a `minimal` route skips that check and admits it. A gateway-wide `minimal` takes the `strict` limits and refuses it.
   - Refusal tests: `/admin%3Bx`, `/admin%3bx/users` and `/admin;x` are answered `400` with no upstream request under a gateway-wide `strict`, `paranoid` and `minimal`, on the two-route topology of QR-003 (a protected `/admin` beside a public `/`). A plain `/admin/users` is the control.
   - Admission tests, same topology, gateway-wide `lenient`: all three spellings select the public `/` route and reach the upstream with a live `;`. This pins the accepted consequence, so the documentation rests on a test. The same requests are answered `400` with no upstream request when the public route declares `strict`.
   - `CanonicalPathGuardTest`, `IdpFrontingCanonicalPathTest` and `GatewayEdgeRouteBffWiringTest.NonCanonicalClientJwksPath` pin the old split (literal refused, `%3B` admitted). Under `strict` every spelling is refused; under `lenient` every spelling is admitted. Rewrite the nested class's Javadoc.
   - Skills: pm-dev-java:java-core, pm-dev-java:java-security, pm-dev-java:junit-core, pm-dev-java-cui:cui-http, pm-dev-java-cui:cui-http-testing
   - Persona: security-expert
3. **Boot rules and the emitted-path review (QR-188, LOW).** `LocationPathReview` runs the fixed `strict` pipeline, so with 3.4 every reader of it refuses a `;`, on a `lenient` gateway too. That would contradict Deliverable 2.
   - Paths a client will request follow the gateway-wide profile: a configured redirect `location`, a portal entry, the BFF return URL (`PendingAuthorizationRecord.sameOrigin` and its callers, `OidcClientRules` included) and the rewrite of an upstream `Location`. Give the review the path-parameter policy as an input and keep every other refusal at `strict`. The readers keep sharing one review, so they cannot disagree (GW-13).
   - An upstream `Location` with a `;` in its path (a servlet container's `;jsessionid=`) is therefore mapped on a `lenient` gateway and relayed unchanged on any other. Under 3.3 it was always mapped, to a gateway URL that the gateway then refused with `400`.
   - Paths the gateway itself serves refuse a `;` under every profile: the reserved OIDC paths, as today, and `portal.path`, new. They are matched by exact equality, and a hop that strips path parameters would see another path. For `portal.path` this closes one half of QR-188; close the other by refusing a percent-encoded character there too, as the reserved paths do, in one shared place instead of two lists.
   - The boot message must keep telling the operator what is wrong. On the bare upgrade it degrades to `the cui-http URL path review refuses it as MATRIX_PARAMETER_DETECTED`. Use a fixed, value-free text that names the matrix parameter (`;`), and leave no check behind that can no longer be reached.
   - Tests, positive and negative, under `strict` and `lenient`, for each reader above.
   - Extend `LocationPathReviewTest.CuiHttpCoverageBoundary` with the `;` and `%3B` spellings, and re-measure the class Javadoc, which cites cui-http 3.3.
   - Skills: pm-dev-java:java-core, pm-dev-java:java-security, pm-dev-java:junit-core
   - Persona: implementer
4. **Configuration reference, guides, threat model and ADRs (QR-194, LOW).** Every page states the behaviour at the head of this pull request.
   - The effects and consequences of `lenient` are a required part (operator decision, 2026-12-27). `doc/configuration/security-and-edge-hardening.adoc` gets one section that states them in full, linked from the `lenient` row, from "path safety", from `doc/user/edge-security.adoc` and from GW-01. It says:
     * what is admitted: a `;` in any path segment, literal or as `%3B`/`%3b`, and that only the gateway-wide profile admits it (the rule of Deliverable 2);
     * what the gateway does with it: it does not strip or interpret the parameter. Route selection, the route's authentication, `allowed_paths` and reserved paths all match the path as written, parameter included, and the upstream receives it. A `%3B` arrives there as a live `;`;
     * the consequence: a back end that strips path parameters, as Servlet containers do, serves `/admin` for `/admin;x`. The gateway saw another path, so the request took a broader route, and with it that route's authentication, or none. This is the route-authorisation bypass QR-003 describes; `lenient` accepts it. Show it with the `/admin` and `/` example;
     * who needs it: matrix parameters (JAX-RS `@MatrixParam`, Spring `@MatrixVariable`) and `;jsessionid=` URL rewriting, with the note that a session id in the path reaches logs and metrics that record paths;
     * what limits it: stay on `strict` unless an upstream needs it; on a `lenient` gateway declare `strict` on every route that does not need path parameters, the broad and public ones first; let no public route enclose a protected path; have the upstream enforce its own authorisation;
     * how to see it: a refused request is counted as `MATRIX_PARAMETER_DETECTED` in `sheriff_security_events_total`; an admitted one leaves no such trace.
   - `doc/configuration/security-and-edge-hardening.adoc`: in "path safety", a `;` or `%3B` in the path is refused unless the gateway-wide profile is `lenient`, and no separate key admits it; in "header-value safety", `strict` and `paranoid` refuse a header value that starts with `javascript:` or `vbscript:`, free text included; `allowed_header_names` / `blocked_header_names` read `_` and `-` as one character and ignore letter case, unlike the `forward` header lists, which compare the exact name. Carry the operator-facing part into `doc/user/edge-security.adoc`.
   - `doc/configuration/validation-rules.adoc`, `doc/configuration/authentication-and-oidc.adoc`, `doc/configuration.adoc`, `doc/user/portal.adoc` and `doc/user/endpoint-routes.adoc`: the `;` and percent-encoding refusals of `portal.path`, portal entries and redirect targets. The page that describes the `Location` rewrite: the `;` case per profile.
   - `doc/technical_aspects.adoc` (QR-194): the finding was right for 3.2. State 3.4: header values get length, character and the script-scheme check, with no Unicode normalisation and no allow or block list; the path pipeline ends with the path-parameter policy.
   - `doc/architecture/tls-and-inbound-security.adoc`: the `;` rule for paths beside the existing one for queries, and that the two differ under `lenient`: a `;` in the query is still forwarded as `%3B`, a `;` in the path is forwarded live.
   - `doc/security-threat-model.adoc`: the cui-http version and what 3.4 owns (Foundation libraries, "does NOT provide"); GW-01 (path-parameter handling is owned, by whom, under which profiles, proven by which test) with its matrix row and its entry under "Gaps to close". GW-01 names the `lenient` bypass as an accepted residual risk with its limits, and its assertion is no longer stated for every profile. GW-13 (the refused spellings, per profile).
   - `doc/adr/0089-*.adoc`: a `;` in a reserved path is still refused at boot, but the reason changes. Under `strict` no spelling reaches it, under `lenient` every spelling does. `doc/adr/0024-*.adoc`: record that `lenient` follows the library preset for path parameters, the consequence, and the rejected alternatives (refuse the `;` under every profile; add a key).
   - Skills: pm-documents:ref-asciidoc, pm-documents:ref-documentation
   - Persona: documenter

**Done when:**

- The root `pom.xml` names `cui-quarkus-parent` 2.3.1, the build resolves cui-http 3.4 with no override in this repository, and `verify` runs all three surefire executions of `api-sheriff` green.
- The landing message lists every test that failed on the bare upgrade, from all three executions, with the fix of each.
- The `%3B` refusal tests of Deliverable 2 fail at `00d6960d` and pass at the head, under a gateway-wide `strict`, `paranoid` and `minimal`.
- The literal-`;` admission test under a gateway-wide `lenient` fails at `00d6960d` and passes at the head, and the same request is refused on a route that declares `strict`.
- A `lenient` route that declares any limit still admits a `;` on a `lenient` gateway.
- The section on the consequences of `lenient` covers all six points of Deliverable 4, and the `lenient` row, "path safety", `doc/user/edge-security.adoc` and GW-01 link to it.
- A search of `doc/` and of the Javadoc under `api-sheriff/src` finds no statement that `%3B` passes a `strict` gateway, that a `;` is refused under every profile, that cui-http leaves matrix parameters to the gateway, or that the build resolves cui-http 3.3.
- The integration-test profile is green, with one integration test that sends `%3B` in a path to the native image under the `strict` profile and receives `400`.
- `verify -Ppre-commit` and `verify` are green through the executor, and the tree carries no unattributed gate churn.
- The pull request's open Sonar read at the head lists zero new-code issues and zero hotspots left to review, with the rules left open named. A failed read is recorded as `unknown`, never as `0`.
- Pull request #757 is closed as superseded, with a comment that names this plan's merged pull request.
- The landing message lists QR-003, QR-188 and QR-194 with one of: fixed (commit), not reproducible (evidence), deferred (reason and owner). QR-003 is listed as fixed under `strict`, `paranoid` and `minimal`, and as an accepted, documented risk under `lenient` (operator decision, 2026-12-27).

## Standing Constraints

- Operator approval, 2026-12-27: the dependency version change `cui-quarkus-parent` 2.3.0 to 2.3.1 (cui-http 3.3 to 3.4). It covers this one change. No new dependency and no other version change without the operator's explicit approval.
- Operator decision, 2026-12-27: `lenient` admits a `;` in a path, as in cui-http, and its effects and consequences are documented. Do not re-open it; the fail-closed rule below does not override it.
- Do not get to green by changing an expectation alone. Each changed assertion is either a behaviour this spec names, or it is reported in the landing message with the reason.
- Out of scope, owned by PLAN-09: forwarding the validated wire form (`validateWirePath`), validating an already-decoded path (`validateDecodedPath`), and removing a client's other spelling of a `set_headers` name (`HeaderNameFold`).
- Pre-1.0 rules of `CLAUDE.md` apply: no deprecation, no backward compatibility, remove instead of keeping.
- Fail closed: where a fix must choose between refusing at boot or request time and continuing in a wider posture, it refuses.
- Build through the executor only (`plan-marshall:build-maven:maven run`).
- Tests: JUnit 5, AAA, CUI generators (`@GeneratorsSource` preferred), no Mockito, PowerMock or Hamcrest; every behavioural fix has a positive and a negative test.
- New INFO/WARN/ERROR log lines use `LogRecord` and are documented in `doc/LogMessages.adoc`; no secret or token value is logged.
- The pull request stays under 150 changed files. If the work would exceed that, stop and report the remainder as deferred in the landing message.
- Sonar: an open finding is fixed in a pushed commit, or dismissed only on the operator's selection, recorded as `operator-selected: {issue-key}: {reason}` and transmitted through `plan-marshall:workflow-integration-sonar:sonar_rest transition`. An `undecidable` read blocks the merge.

## Claim Labels

- OBSERVED: the parent change 2.3.0 to 2.3.1 differs only in `version.cui.http` 3.3 to 3.4 — read at the published POMs of `cui-quarkus-parent`, `cui-java-parent` and `cui-java-bom`, 2.3.0 against 2.3.1
- OBSERVED: two CI jobs of #757 (`build (27)`, `sonar-build`, run 52170749384) report the same three failures out of 7265 tests: `ReservedPathRulesTest.shouldRefuseANonCanonicalPath` rows 5 and 16 (the refusal text no longer names the matrix parameter) and `ServerModeCookieHeaderCapTest.declaredKeyNeverLowersTheBaseline` (`allowPathParameters` expected `true`, was `false`) — read at the job logs; the log of `build (25)` was not available
- OBSERVED: that list is not complete — `api-sheriff/pom.xml` runs the unit tests in three surefire executions, `default-test` failed, and neither `quarkus-fork-tests` nor `isolated-fork-tests` appears in the logs — read at `api-sheriff/pom.xml` § `isolated-fork-tests`
- OBSERVED: the integration tests of #757 are green, so no integration test covers `%3B` in a path — read at the check `integration-tests / test` of #757
- HYPOTHESIS: hidden behind the first execution, `GatewayEdgeRouteTest` fails on the component count (29 against 30) and on the `LENIENT` round trip, and `GatewayEdgeRouteBffWiringTest` fails on its two `strict` `%3B` rows — confirm/refute at `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/edge/GatewayEdgeRouteTest.java` § `tripwiresOnSecurityConfigurationComponentDrift` and `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/edge/GatewayEdgeRouteBffWiringTest.java` § `shouldReachAMatrixParameterPathOnlyWithTheSemicolonEncoded` (verify-at-outline)
  - verdict: corroborated | checked_at: 89ab86e5160f3289fe3fc5e2390b00e0454f038e | by: quality-report-2026-12/analyze | rescoped: n/a | evidence: Bare-upgrade run at 65fcccad (progress file): the predicted GatewayEdgeRouteTest and GatewayEdgeRouteBffWiringTest failures plus six more GatewayEdgeRouteTest cases with the same cause
- OBSERVED: `builderSeededFrom` does not set `allowPathParameters`, and `SecurityConfiguration` 3.4 has no builder seeded from an instance — read at `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/model/SecurityConfigurations.java` § `builderSeededFrom` and cui-http tag `3.4` § `SecurityConfiguration`
- OBSERVED: 3.4 refuses a `;` in the decoded path under `strict`, `paranoid` and `defaults` and admits it under `lenient` — read at cui-http tag `3.4`, `doc/upgrade-notes.adoc` § "A `;` in a URL path is rejected"
- OBSERVED: the pre-route path check runs under the gateway-wide configuration, and a route whose configuration differs from it re-checks the canonical path after route selection, unless the route is `minimal` — read at `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/pipeline/BasicChecksStage.java` § `validatePath` and `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/pipeline/ThoroughChecksStage.java` § `reRunPipelines`
- OBSERVED: a gateway-wide `minimal` resolves to the `strict` limits — read at `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/model/SecurityProfile.java` § `limitsProfile`
- OBSERVED: `CanonicalPathGuard` runs directly after `BasicChecksStage` and rejects only the raw `;` — read at `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/GatewayEdgeRoute.java` § `canonicalPathGuard.process` and `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/pipeline/CanonicalPathGuard.java` § `process`
- OBSERVED: `LocationPathReview` is read by the reserved-path, portal and redirect boot rules, by `LocationRewriter` and by `PendingAuthorizationRecord` — read at the callers of `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/http/LocationPathReview.java` § `refusalReason`
- HYPOTHESIS: the client-side changes of 3.4 (failure texts, cancellation, ping) change nothing the gateway asserts or documents — confirm/refute at cui-http tag `3.4`, `doc/upgrade-notes.adoc` against the uses of `de.cuioss.http.client` under `api-sheriff/src` (verify-at-outline)
  - verdict: corroborated | checked_at: 89ab86e5160f3289fe3fc5e2390b00e0454f038e | by: quality-report-2026-12/analyze | rescoped: n/a | evidence: de.cuioss.http.client is used only in RetryingJwksLoaderTest and EgressTlsPostureArchTest at 89ab86e5
- HYPOTHESIS: no statement of the old behaviour stands outside the pages Deliverable 4 names — confirm/refute at a search of `doc/`, `README.adoc` and the Javadoc for `%3B`, "matrix", "cui-http 3.", "header value" and `header_names` (verify-at-outline)
  - verdict: corroborated | checked_at: 89ab86e5160f3289fe3fc5e2390b00e0454f038e | by: quality-report-2026-12/analyze | rescoped: n/a | evidence: Search of doc/, README.adoc and api-sheriff/src/main at 89ab86e5 finds no statement of the old behaviour

## Expected Surface

- OBSERVED: `pom.xml`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/model/SecurityConfigurations.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/PortalRules.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/ReservedPathRules.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/http/LocationPathReview.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/pipeline/CanonicalPathGuard.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/routing/LocationRewriter.java`
- HYPOTHESIS: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/RouteTableBuilder.java`
- HYPOTHESIS: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/TerminalActionRules.java`
- HYPOTHESIS: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/OidcClientRules.java`
- HYPOTHESIS: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/pending/PendingAuthorizationRecord.java`
- HYPOTHESIS: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/login/LoginFlow.java`
- HYPOTHESIS: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/login/SessionWidening.java`
- HYPOTHESIS: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/login/ReturnTargetScopes.java`
- HYPOTHESIS: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/reserved/LoginInitiationEndpoint.java`
- HYPOTHESIS: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/reserved/StepUpEndpoint.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/config/validation/rule/PortalRulesTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/config/validation/rule/ReservedPathRulesTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/config/validation/rule/TerminalActionRulesRedirectTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/edge/GatewayEdgeRouteBffWiringTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/edge/GatewayEdgeRouteTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/edge/ServerModeCookieHeaderCapTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/http/LocationPathReviewTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/pipeline/BasicChecksStageTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/pipeline/CanonicalPathGuardTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/pipeline/IdpFrontingCanonicalPathTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/routing/LocationRewriterTest.java`
- HYPOTHESIS: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/bff/`
- HYPOTHESIS: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/pipeline/ThoroughChecksStageTest.java`
- HYPOTHESIS: `integration-tests/src/test/java/de/cuioss/sheriff/gateway/integration/SecurityProfileModeIT.java`
- OBSERVED: `doc/adr/0024-Inbound_filter_modes_minimal_is_a_partial_disable_retaining_the_body_cap_and_path_allowlist_and_is_refused_on_authenticated_and_BFF_routes.adoc`
- OBSERVED: `doc/adr/0089-The_boot_refuses_a_reserved_path_its_configured_spelling_cannot_reach.adoc`
- OBSERVED: `doc/architecture/tls-and-inbound-security.adoc`
- OBSERVED: `doc/configuration.adoc`
- OBSERVED: `doc/configuration/authentication-and-oidc.adoc`
- HYPOTHESIS: `doc/configuration/routing-and-forwarding.adoc`
- OBSERVED: `doc/configuration/security-and-edge-hardening.adoc`
- OBSERVED: `doc/configuration/validation-rules.adoc`
- OBSERVED: `doc/security-threat-model.adoc`
- OBSERVED: `doc/technical_aspects.adoc`
- OBSERVED: `doc/user/edge-security.adoc`
- OBSERVED: `doc/user/endpoint-routes.adoc`
- OBSERVED: `doc/user/portal.adoc`

## Dependencies and Sequencing

- Depends on: none
- Overlaps with: every plan of this epic touches at least one of these files or builds on the upgraded library, so this plan runs first and alone; PLAN-01 to PLAN-09 declare it as their dependency.
- Adjacent to: the wire-form forwarding and the decoded-path validation on the dispatch, WebSocket and asset paths stay as they are; PLAN-09 replaces them with the 3.4 canonical-path contract.

## Hand-Off Command

```text
/land-spec .plan/orchestrator/quality-report-2026-12/plans/PLAN-10-cui-http-3-4-upgrade.md
```

Append `effort=<level>` to name the effort. The queue row's lane is `runbook`.

## Write-Boundary

The plan implementing this spec touches only its own repository source and tests. It creates and edits
NO file under `.plan/orchestrator/` other than its own `inbox/{sender}-{seq}` message. The orchestrator
owns every other ledger write. The plan reports its outcome through its PR and its inbox message. See
`persona-plan-orchestrator/standards/orchestration-model.md` § Ledger Write-Boundary.
