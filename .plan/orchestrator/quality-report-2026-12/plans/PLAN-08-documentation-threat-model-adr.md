# PLAN-08: Documentation, threat model and ADR corpus

epic: quality-report-2026-12
workstream: WS-05

> Staged plan spec — one shippable unit of work, implemented through `/land-spec` (runbook lane).
> This spec is SELF-SUFFICIENT: the emitted command is a one-line pointer and carries no brief.
> The full text, proof and recommendation of every finding named below is in
> `.plan/orchestrator/quality-report-2026-12/archive/quality-report/findings.adoc` under the heading `=== QR-NNN` (the review reports, archived in this epic).
> See `persona-plan-orchestrator/standards/orchestration-model.md` for the tier and hand-off contract.

## Objective

Bring the documentation back to the code: threat-model entries marked COVERED without a test or missing altogether, configuration and user guides whose minimal examples cannot boot, ADRs that contradict themselves or the index, diagrams with stale labels, and the agent instruction files that disagree with each other. Documentation only; a statement that is wrong because the code is wrong is owned by the code plan that fixes it.

Findings carried: 43 (3 MEDIUM, 33 LOW, 7 INFO). This is a deliberately large plan (plan profile `consolidating`, operator decision 2026-12-25): many findings of one code area are fixed in one pull request.

## Deliverables

1. **Threat model: coverage claims, missing entries, cited versions.** Fix every finding listed here, highest severity first; each fix carries the regression test named in the Standing Constraints.
   - QR-193 (LOW) — The threat model's status texts and 'Gaps to close' list are stale: three of the four concrete gaps are closed — at doc/security-threat-model.adoc:478-482 (GW-01), 1010 ff. and 5290-5305 (GW-06), 3814-3816 and 5306-5311 (BFF-13)
   - QR-195 (LOW) — FAPI status and BFF-14 say a refused token response is proven at unit level only; an integration test proves it on the stack — at doc/fapi_status.adoc:308-310; doc/security-threat-model.adoc:3922-3923; integration-tests/src/test/java/de/cuioss/sheriff/gateway/integration/BffUnboundTokenResponseIT.java:49-61, 114-120
   - QR-199 (LOW) — The threat model contradicts itself or uses undefined terms in several places — at doc/security-threat-model.adoc:31-33 vs 5211-5213 (COVERED); 1295 (DELIVERED) and legend 30-42; 4888-4889 vs 5261 (BFF-21 no-store); 112-114 (TokenStore); 85/1373/1382 vs 3148/3195 (unknown-kid fetch); 2491 vs ADR-0081 (problem-doc members); STRIDE table 309-376
   - QR-201 (LOW) — Several COVERED threat-model entries name no test, and the attack tests they rest on live in another repository — at doc/security-threat-model.adoc matrix (GW-05, GW-07, GW-10, GW-11, BFF-01, BFF-03..06, BFF-10..13); api-sheriff/src/test/java/de/cuioss/sheriff/gateway/auth/TokenValidatorProducerTest.java:128-150
   - QR-202 (LOW) [verdict: corrected] — Threat classes missing from the model (supply chain and certificate reload clearly absent; others narrowly scoped) — at doc/security-threat-model.adoc (whole catalogue); web-cache-deception at 5110 (portal only), slowloris at 1325 (GW-07, inbound only)
   - Skills: pm-documents:ref-asciidoc, pm-documents:ref-documentation
   - Persona: security-expert
2. **Configuration reference and architecture pages.** Fix every finding listed here, highest severity first; each fix carries the regression test named in the Standing Constraints.
   - QR-071 (LOW) — A weakening auth override is said to be 'called out in the boot log', but no record does that — at doc/configuration/authentication-and-oidc.adoc:23-24; doc/user/anchors.adoc:148-155 (Override WARN column: No); doc/LogMessages.adoc:38, 66; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/RouteTableBuilder.java:553; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/events/EventType.jav
   - QR-072 (LOW) — Three recipes put the trust-store password on the process command line without a caution — at doc/configuration/tls-and-egress.adoc:344; doc/user/bff-oidc-common.adoc:585; doc/user/tls-scenarios.adoc:775
   - QR-147 (LOW) — 'An endpoint file without auth fails the boot' is wrong when each of its routes declares its own auth — at doc/configuration/authentication-and-oidc.adoc:14, 30; doc/configuration/validation-rules.adoc:28-30; doc/user/endpoint-routes.adoc:51-52, 851-854; correct in doc/user/anchors.adoc:148-151; code api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/AuthRules.java:88-108
   - QR-149 (LOW) — The TLS key-material diagram says the BFF back-channel has no trust seam of its own, contradicting the text around it and the code — at doc/resources/diagrams/tls-key-material.svg (labels 'its only route', 'no trust seam of its own'), embedded in doc/user/tls-scenarios.adoc:66; against doc/user/tls-scenarios.adoc:508-512
   - QR-150 (LOW) — Five further diagrams differ from code or text in single labels — at doc/resources/diagrams/{asset-and-redirect-actions,route-matching-and-policy-resolution,configuration-layers,base-bearer-sequence,compose-sample-topology}.svg; api-sheriff/src/main/resources/schema/endpoint.schema.json:325; doc/variants/01-base-gateway.adoc:37-41
   - QR-153 (LOW) — Single wrong statements in reference and guides — at doc/configuration.adoc:90, 138-141; doc/user/environment-variable-overrides.adoc:519, 137-139, 609-610; doc/README.adoc:169 vs .github/project.yml:10; doc/user/tls-scenarios.adoc:912; deployment/compose-sample/docker/sheriff-config/gateway.yaml:103-104
   - QR-154 (LOW) — Two defaults are missing in the oidc reference — at doc/configuration/authentication-and-oidc.adoc:948-953 (session.refresh.leeway_seconds), :769-771 (logout.post_logout_redirect_uri); api-sheriff/src/main/java/de/cuioss/sheriff/gateway/quarkus/BffRuntimeProducer.java:329, 1672-1675
   - QR-198 (LOW) — The architecture overview says the only server-side state is the session store, but both session modes keep more — at doc/architecture/README.adoc:13-15; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/quarkus/BffRuntimeProducer.java:708-711 (session store, conditional), 718-719 (pending store, unconditional); bff/pending/, bff/logout/LogoutTokenReplayGuard
   - QR-203 (LOW) — The error contract page omits the bodyless refusals of WebSocket routes and has no row for 426 or 431 — at doc/architecture/observability-and-errors.adoc:40-46 (_error_contract), status table 55-165; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/terminal/WebSocketUpgradeGate.java:46-71; TerminalDispatch.java:523-532, 602-616
   - QR-230 (INFO) — Repetition and one table that describes what the gateway does not do — at doc/configuration/routing-and-forwarding.adoc:841-867 (emit row and precedence table) against :905-908
   - QR-246 (INFO) — Small inaccuracies in the architecture, analysis and agent documents — at doc/features-analysis.adoc:313-314, 223; doc/architecture/terminal-actions-and-protocols.adoc:151; doc/development/context-path-verification.adoc:325; CLAUDE.md (Git Workflow step 8, Javadoc rule); .github/workflows/maven.yml:20
   - Skills: pm-documents:ref-asciidoc, pm-documents:ref-documentation, pm-documents:ref-svg-diagrams
   - Persona: documenter
3. **User guides, README and entry documents.** Fix every finding listed here, highest severity first; each fix carries the regression test named in the Standing Constraints.
   - QR-028 (MEDIUM) — The mandatory front proxy with a request-head timeout is missing from every entry document, and the TLS guide recommends direct exposure — at stated in doc/user/edge-security.adoc:818-846, doc/security-threat-model.adoc:1349-1358 (GW-07); missing in README.adoc:177 (Known Limitations), doc/user/README.adoc, doc/user/container-image.adoc:240, doc/user/compose-sample.adoc; contradicted by doc/user/tls-scenarios.adoc:88-95
   - QR-061 (MEDIUM) — token_validation is mandatory at every boot, but the BFF guides' 'minimal' configurations omit it and the reference says only bearer routes need it — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/auth/TokenValidatorProducer.java:170-201; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/quarkus/BffRuntimeProducer.java:461, 666-668; doc/configuration/authentication-and-oidc.adoc:185-186; doc/configuration/validation-rules.adoc:74; doc/arch
   - QR-146 (LOW) — The README quick start cannot start: it mounts no configuration — at README.adoc:143-151; against doc/user/container-image.adoc:172-177
   - QR-148 (LOW) — The compose guide's sign-out instruction does not sign out — at doc/user/compose-sample.adoc:254-256; against doc/user/bff-session.adoc:1014-1022
   - QR-151 (LOW) — Two guides disagree on whether a moved management port can be fixed by overriding the health check — at doc/user/container-image.adoc:267-269; against doc/user/tls-edge.adoc:627-630, doc/user/tls-scenarios.adoc:407-408
   - QR-152 (LOW) — The keycloak.yaml example publishes the IdP token endpoint forward-all and refers to a 'manifest' no document defines — at doc/user/endpoint-routes.adoc:171-197; 'manifest' also in doc/variants/01-base-gateway.adoc:76 and doc/resources/diagrams/bff-token-mediation.svg; against doc/user/compose-sample.adoc:492-528
   - QR-155 (LOW) — Operator topics without a home: upgrade and rollback, monitoring, and what an identity-provider outage does — at doc/user/README.adoc (contents list, 36-183); fragments in doc/user/downstream-parent.adoc:170-176, README.adoc
   - QR-200 (LOW) — Security reasoning and evidence cite library versions the build no longer uses (Vert.x 4.5.34, Quarkus 3.40.1, cui-http 3.1) — at pom.xml:5-9 (parent 2.2.0), 103-108 (stale re-measure comment); doc/security-threat-model.adoc:51, 2302; doc/user/protocol-routes.adoc:154; doc/development/protocol-processors.adoc:115; api-sheriff/src/main/resources/application.properties:220, 480; doc/adr/0088; doc/architecture/observability-and-e
   - QR-229 (INFO) — Change history inside current-state documents — at doc/user/anchors.adoc:169, 195, 250; doc/configuration/tls-and-egress.adoc:652, 667; anchor id _jwks_verify_hostname_reads_nothing_today (tls-and-egress.adoc:587)
   - Skills: pm-documents:ref-asciidoc, pm-documents:ref-documentation
   - Persona: documenter
4. **ADR corpus and index.** Fix every finding listed here, highest severity first; each fix carries the regression test named in the Standing Constraints.
   - QR-021 (MEDIUM) — The 429 of a blocked source is withheld for Host values a route declares, so the response differential enumerates which host names the gateway declares in match.host — at doc/adr/0076-...adoc:160-161; doc/user/edge-security.adoc:421-425; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/detection/SourceKeyResolver.java:121,156-162; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/admission/SourceGate.java:241-277
   - QR-125 (LOW) — ADR-0058 and ADR-0083 say the RFC 9470 step-up re-drive has no live caller / is unwired, but the code wires it and ADR-0086 and fapi_status call it reachable; ADR-0086 also gives a false reason for the scope narrowing — at doc/adr/0058-...adoc:176-180 (decision 12); doc/adr/0083-...adoc:122-126 (Risks); doc/adr/0086-...adoc:272-274; doc/fapi_status.adoc:94-96; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/reserved/StepUpEndpoint.java:318; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/quarkus/BffRuntime
   - QR-126 (LOW) — ADR-0058 decision 19 contradicts itself on who checks the DPoP binding of issued tokens — at doc/adr/0058-...adoc:232 against :328
   - QR-127 (LOW) — ADR-0069 still promises an internal IdP needs 'one configuration key' and has 'no private-address rule', which ADR-0082 made untrue — at doc/adr/0069-...adoc:71-73,182; doc/adr/0082-...adoc:24-39
   - QR-128 (LOW) — ADR-0010 says every config file is bounded and the limits are shared constants, but NeutralPolicyConfigSource is a third reader of gateway.yaml with its own copies and no 512 KiB file bound — at doc/adr/0010-...adoc:28,60-68; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/NeutralPolicyConfigSource.java:196-198,362-371,416-420; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/load/ConfigLoader.java:151,455-456
   - QR-129 (LOW) [verdict: corrected] — Four ADR Links cite the wholly-superseded ADR-0005 as the live edge-seam rule without a note; the ADR-0027 readiness citations are NOT a defect because ADR-0074 carries that section forward unchanged — at doc/adr/0011:158, 0017:89, 0025:233, 0033:140 (cite ADR-0005, superseded by ADR-0062); vs doc/adr/0039:107,129 and 0063:41,235 (cite ADR-0027 #_live_key_set_readiness)
   - QR-131 (LOW) — ADR-0001 describes a JVM container image that does not exist, and states both that the newer CI leg 'must stay green' and that it 'can go red' — at doc/adr/0001-...adoc:29 against :54; api-sheriff/src/main/docker/ (Dockerfile.native, Dockerfile.native.jfr only); doc/adr/0042-...adoc:60-64
   - QR-132 (LOW) — The ADR index in doc/README.adoc has outdated rows and the numbering gaps cannot be traced, and two files still cite removed ordinals — at doc/README.adoc:169 (ADR-0001 row); .github/project.yml:10; deployment/compose-sample/.env; .plan/orchestrator/api-sheriff-0-3-0/workstreams/WS-02-management-plane-introspection.md:15
   - QR-133 (LOW) — Several smaller ADR statements no longer match the code — at doc/adr/0009:22; 0018:119; 0033:51; 0043:60; 0020:87; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/boot/ConfigBootPipeline.java:264-282; .../edge/relay/ResponseStage.java:435; .../gateway|asset|quarkus/package-info.java
   - QR-134 (LOW) — ADR-0051 justifies an unconditional WARN with 'a repeat needs a new login', which ADR-0046's accepted cookie-mode replay contradicts — at doc/adr/0051-...adoc:77-78; doc/adr/0046-...adoc (accepted costs)
   - QR-221 (INFO) — ADR-0086, 0087 and 0088 do not follow the four-section skeleton of adr-writing.adoc, and no test checks headings — at doc/development/adr-writing.adoc:105-119; doc/adr/0086-...adoc; 0087; 0088
   - QR-222 (INFO) — ADR-0057's unqualified 'supersedes: 0049' metadata disagrees with ADR-0049's status, which is superseded only for its session half — at doc/adr/0049-...adoc:25; doc/adr/0057-...adoc:15 (supersedes: 0049), :25 (status 'Accepted')
   - QR-223 (INFO) — ADRs carry dates, commit ids, run ids and issue numbers their own header forbids, citing a CLAUDE.md rule that does not exist — at doc/adr/0011-...adoc:20-22 (and the same header comment in ~18 records); 0062:75 (commit 90a89a5d); 0064:62 (Amendment 2026-10-26); 0070 (workflow run id)
   - QR-224 (INFO) — Two unclear ADR sentences — at doc/adr/0023-...adoc:35; doc/adr/0077-...adoc:72
   - Skills: pm-documents:ref-asciidoc, pm-documents:ref-documentation
   - Persona: documenter
5. **Agent instruction files, project skills and contributor pages.** Fix every finding listed here, highest severity first; each fix carries the regression test named in the Standing Constraints.
   - QR-196 (LOW) — The integration-test skill describes the readiness check the opposite way to the code — at .claude/skills/run-integration-tests/SKILL.md (readiness bullet and token-sheriff gotchas, incl. line 25); api-sheriff/src/main/java/de/cuioss/sheriff/gateway/quarkus/GatewayReadinessCheck.java:69-78
   - QR-197 (LOW) — AGENTS.md and CLAUDE.md give opposite instructions on two points — at AGENTS.md:66-73 (Before Every Commit), :183-184 (step 8); CLAUDE.md (Pre-Commit Process, Git Workflow step 8); doc/development/README.adoc:184-185 (Scope)
   - QR-204 (LOW) — Contributor pages keep statements from finished work that the current code contradicts — at doc/development/bff-session.adoc:461-463, 488-490; doc/development/compose-sample.adoc:183; doc/development/integration-test-topology.adoc:312; doc/development/build-gate-discipline.adoc:462
   - QR-205 (LOW) — Two project skills point at things that do not exist: the epic-closeout ledger directory and a step of release.yml — at .claude/skills/epic-closeout/SKILL.md:17, 44, 86, 241; .claude/skills/release/steps/08-verify-exactly-one.md:169; .github/workflows/release.yml:1102, 1365
   - Skills: pm-documents:ref-asciidoc, pm-documents:ref-documentation
   - Persona: documenter
6. Residue of the PLAN-05 landing (#760, 3167dab4): statements the change left stale. QR-164 remainder: the ordinal in bff/reserved/UserInfoEndpoint.java (a sixth-minus-one reserved gateway path) and the wording server-mode BFF in UserInfoEndpoint.java, edge/reserved/package-info.java and a comment of edge/GatewayEdgeRoute.java, where the cookie mode serves the same endpoints. QR-244: doc/adr/0018 still says a cookie of a withdrawn key carries a key id the gateway does not hold. doc/development/README.adoc still names FORMAT_VERSION 2 of the sealed cookie (it is 3 and binds issuer and client id). doc/adr/0073 lists UPSTREAM_ERROR as raised after stage 4 only, while a failed discovery of a login start raises it before the trust boundary on a session route.
   - Skills: pm-documents:ref-asciidoc, pm-documents:ref-documentation, pm-dev-java:javadoc
   - Persona: documenter

**Done when:**

- Every statement a listed finding names reads the same as the code at the head of the pull request, or the finding is reported as not reproducible with the file and line that shows it.
- Every cross-reference and anchor the changed pages carry resolves; the AsciiDoc validation of the changed files reports no error.
- The pull request's open Sonar read at the head lists zero new-code issues and zero hotspots left to review, with the rules left open named. A failed read is recorded as `unknown`, never as `0`.
- The landing message lists every finding id of this spec with one of: fixed (commit), not reproducible (evidence), deferred (reason and owner).
- For deliverable 6: every statement it names reads as the code at the head behaves, and a search of the sources and doc/ for the old wording (sixth-minus-one, FORMAT_VERSION 2 of the sealed cookie, a key id the gateway does not hold) finds no further place.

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

- OBSERVED: all 43 findings listed under Deliverables carry a verification verdict (confirmed, corrected, known or unsettled, flagged per item where not confirmed) recorded at `1547a67d` — read at `.plan/orchestrator/quality-report-2026-12/archive/quality-report/findings.adoc` § `QR-NNN` and `.plan/orchestrator/quality-report-2026-12/archive/quality-report/method-and-coverage.adoc`
  - verdict: corroborated | checked_at: 3c7a194d | by: quality-report-2026-12/cleanup | rescoped: n/a | evidence: 43 finding ids under Deliverables (claim: 43); each has an entry in archive/quality-report/findings.adoc (missing: none)
- OBSERVED: `f77c0834` differs from `1547a67d` only by the eight report files, which have since been moved into this epic's `archive/quality-report/` — read at `git diff --stat 1547a67d f77c0834`
  - verdict: corroborated | checked_at: 3c7a194d | by: quality-report-2026-12/cleanup | rescoped: n/a | evidence: git diff --name-only 1547a67d f77c0834: 8 files, all under doc/quality-report/
- HYPOTHESIS: each finding still reproduces at the head the plan starts from — confirm/refute at the first file and symbol each finding names in its Deliverables line (verify-at-outline)
  - verdict: unverifiable | checked_at: 3c7a194d | by: quality-report-2026-12/cleanup | rescoped: n/a | evidence: not read finding by finding; 29 of 67 files cited under Deliverables changed between f77c0834 and 3c7a194d (#758, #760, #761, #763): maven.yml, release.yml, Dockerfile.native, StepUpEndpoint.java, RouteTableBuilder.java, SourceKeyResolver.java, GatewayEdgeRoute.java, SourceGate.java, TerminalDispatch.java, BffRuntimeProducer.java, application.properties, LogMessages.adoc, observability-and-errors.adoc, terminal-actions-and-protocols.adoc, configuration.adoc, authentication-and-oidc.adoc, validation-rules.adoc, compose-sample.adoc, context-path-verification.adoc, fapi_status.adoc, security-threat-model.adoc, bff-session.adoc, compose-sample.adoc, container-image.adoc, downstream-parent.adoc, edge-security.adoc, endpoint-routes.adoc, protocol-routes.adoc, tls-scenarios.adoc; the lane confirms each finding before it builds on it
- HYPOTHESIS: the recommendation recorded for each finding is the right fix — confirm/refute at `.plan/orchestrator/quality-report-2026-12/archive/quality-report/findings.adoc` § `QR-NNN` Recommendation against the implementing source (verify-at-outline)
  - verdict: unverifiable | checked_at: 3c7a194d | by: quality-report-2026-12/cleanup | rescoped: n/a | evidence: a recommendation is confirmed by the fix and its test, which the plan writes; nothing to read before

## Expected Surface

- OBSERVED: `.claude/skills/epic-closeout/SKILL.md`
- OBSERVED: `.claude/skills/release/steps/08-verify-exactly-one.md`
- OBSERVED: `.claude/skills/run-integration-tests/SKILL.md`
- OBSERVED: `AGENTS.md`
- OBSERVED: `CLAUDE.md`
- OBSERVED: `README.adoc`
- OBSERVED: `doc/LogMessages.adoc`
- OBSERVED: `doc/README.adoc`
- OBSERVED: `doc/architecture/README.adoc`
- OBSERVED: `doc/architecture/observability-and-errors.adoc`
- OBSERVED: `doc/architecture/terminal-actions-and-protocols.adoc`
- OBSERVED: `doc/configuration.adoc`
- OBSERVED: `doc/configuration/authentication-and-oidc.adoc`
- OBSERVED: `doc/configuration/routing-and-forwarding.adoc`
- OBSERVED: `doc/configuration/tls-and-egress.adoc`
- OBSERVED: `doc/configuration/validation-rules.adoc`
- OBSERVED: `doc/development/README.adoc`
- OBSERVED: `doc/development/adr-writing.adoc`
- OBSERVED: `doc/development/bff-session.adoc`
- OBSERVED: `doc/development/build-gate-discipline.adoc`
- OBSERVED: `doc/development/compose-sample.adoc`
- OBSERVED: `doc/development/context-path-verification.adoc`
- OBSERVED: `doc/development/integration-test-topology.adoc`
- OBSERVED: `doc/development/protocol-processors.adoc`
- OBSERVED: `doc/fapi_status.adoc`
- OBSERVED: `doc/features-analysis.adoc`
- OBSERVED: `doc/resources/diagrams/`
- OBSERVED: `doc/security-threat-model.adoc`
- OBSERVED: `doc/user/README.adoc`
- OBSERVED: `doc/user/anchors.adoc`
- OBSERVED: `doc/user/bff-cookie.adoc`
- OBSERVED: `doc/user/bff-oidc-common.adoc`
- OBSERVED: `doc/user/bff-session.adoc`
- OBSERVED: `doc/user/compose-sample.adoc`
- OBSERVED: `doc/user/container-image.adoc`
- OBSERVED: `doc/user/context-path.adoc`
- OBSERVED: `doc/user/downstream-parent.adoc`
- OBSERVED: `doc/user/edge-security.adoc`
- OBSERVED: `doc/user/endpoint-routes.adoc`
- OBSERVED: `doc/user/environment-variable-overrides.adoc`
- OBSERVED: `doc/user/protocol-routes.adoc`
- OBSERVED: `doc/user/tls-edge.adoc`
- OBSERVED: `doc/user/tls-scenarios.adoc`
- OBSERVED: `doc/variants/01-base-gateway.adoc`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/reserved/UserInfoEndpoint.java` [append]
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/reserved/package-info.java` [append]
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/GatewayEdgeRoute.java` [append]
- OBSERVED: `doc/adr/0018-BFF_session_mode_is_one_SessionBinding_seam_behind_a_fixed_reserved-path_and_CSRF_model.adoc`
- OBSERVED: `doc/adr/0073-Untrusted_callers_get_the_unrouted_404_for_every_rejection_raised_before_the_trust_boundary.adoc`

## Dependencies and Sequencing

- Depends on: PLAN-10
- Overlaps with: every code plan on `doc/security-threat-model.adoc` and single guide pages. Prefer to run it after PLAN-01..06 have landed, so it corrects the pages against the fixed code.
- Builds on PLAN-10: it brings the cui-http version, the GW-01 path-parameter text with its matrix row and "Gaps to close" entry, ADR-0024 and ADR-0089 to cui-http 3.4. QR-193 (its GW-01 part), QR-199 and QR-200 (its cui-http part) are re-read against that text; what PLAN-10 already corrected is reported as not reproducible.
- Adjacent to: QR-022, QR-023 and QR-040 (token validation) and the fifteen session findings in code Token Sheriff 0.9.11 replaces are owned by the epic `api-sheriff-tokensheriff-dedup` (PLAN-05 there), not by this epic.

## Hand-Off Command

```text
/land-spec .plan/orchestrator/quality-report-2026-12/plans/PLAN-08-documentation-threat-model-adr.md
```

Append `effort=<level>` to name the effort. The queue row's lane is `runbook`.

## Write-Boundary

The plan implementing this spec touches only its own repository source and tests. It creates and edits
NO file under `.plan/orchestrator/` other than its own `inbox/{sender}-{seq}` message. The orchestrator
owns every other ledger write. The plan reports its outcome through its PR and its inbox message. See
`persona-plan-orchestrator/standards/orchestration-model.md` § Ledger Write-Boundary.
