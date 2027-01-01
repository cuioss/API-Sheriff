# PLAN-03: Configuration loading and validation fail closed

epic: quality-report-2026-12
workstream: WS-02

> Staged plan spec — one shippable unit of work, implemented through `/land-spec` (runbook lane).
> This spec is SELF-SUFFICIENT: the emitted command is a one-line pointer and carries no brief.
> The full text, proof and recommendation of every finding named below is in
> `.plan/orchestrator/quality-report-2026-12/archive/quality-report/findings.adoc` under the heading `=== QR-NNN` (the review reports, archived in this epic).
> See `persona-plan-orchestrator/standards/orchestration-model.md` for the tier and hand-off contract.

## Objective

Make the configuration surface fail closed: every key that parses either acts at request time or is refused at boot, an empty or half-read configuration never boots into a wider posture than the one written, and the validation rules certify what the runtime matches. This plan carries the declared-but-unenforced security_filter limits, the blank asset directory, the anchor coverage mismatch and the unset-versus-empty environment substitution.

Findings carried: 38 (3 HIGH, 9 MEDIUM, 23 LOW, 3 INFO). This is a deliberately large plan (plan profile `consolidating`, operator decision 2026-12-25): many findings of one code area are fixed in one pull request.

## Deliverables

1. **Configuration loading: YAML documents, environment substitution, secrets.** Fix every finding listed here, highest severity first; each fix carries the regression test named in the Standing Constraints.
   - NEW-B-01 (MEDIUM) — The env-substitution engine conflates an UNSET variable (fails boot closed) with a SET-but-EMPTY variable (substitutes "" silently), so every ${VAR}-sourced security scalar can be driven to the empty string by an exported-empty env var without any boot error - the systemic root of QR-005, not limited to asset.directory — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/load/EnvSecretResolver.java:153-183 (resolve); lookup defaults to System::getenv (lines ~69,89); shared by TopologyResolver via the same D4 engine
   - QR-025 (MEDIUM) — A key written twice in a YAML config file is accepted silently and the last occurrence wins — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/load/ConfigLoader.java:437,928-937,480-512
   - QR-026 (MEDIUM) — Everything after a '---' document separator in a configuration file is ignored silently — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/load/ConfigLoader.java:437 vs 501-504
   - QR-086 (LOW) — A YAML alias at a scalar value is not rejected and binds a wrong value (the anchor name), e.g. a content_security_policy becomes an invalid directive — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/load/ConfigLoader.java:437,468-482
   - QR-089 (LOW) — Every YAML syntax error in a config file is reported as a bomb-protection trip, and the message can echo a literal secret from the file — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/load/ConfigLoader.java:505-509
   - QR-141 (LOW) — Placeholders in map keys stay literal and are not refused; duplicate pairs from one whole-map variable are dropped — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/load/ConfigLoader.java:523-577 (substitute), 749-763 (coerceMap)
   - QR-142 (LOW) — A !!binary scalar lets a literal secret pass the rule that a secret must be a bare ${VAR} reference — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/load/ConfigLoader.java:289-297
   - QR-144 (LOW) — A missing endpoints/ directory boots a gateway with no routes and no message — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/load/ConfigLoader.java:395-399
   - QR-227 (INFO) — Inputs that YAML or the shell reads differently from the operator's intent, including an empty client_ca that passes the null-only mTLS check — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/load/{ConfigLoader,EnvSecretResolver}.java; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/tls/MtlsServerCustomizer.java:80-86
   - Skills: pm-dev-java:java-core, pm-dev-java:java-security, pm-dev-java-cui:cui-logging
   - Persona: security-expert
2. **Validation rules: anchors, reserved paths, terminals, cross-field checks.** Fix every finding listed here, highest severity first; each fix carries the regression test named in the Standing Constraints.
   - QR-004 (HIGH) — Anchor coverage is certified on a normalised prefix but the runtime matches the raw prefix, so a trailing- or missing-slash covering route leaves the bare namespace to a broader public route — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/AnchorRules.java:273-290; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/RouteTableBuilder.java:229-237; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/routing/RouteMatcher.java:97-106,170-179; api-sheriff/sr
   - QR-005 (HIGH) — A blank asset.directory boots and serves the process working directory, which in the shipped image holds the config and certificate mounts — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/TerminalActionRules.java:383; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/assembly/AssetSources.java:67-72; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/asset/DirectoryAssetSource.java:175; api-sheriff/src
   - QR-036 (MEDIUM) — The gRPC exemption from the anchor containment squatter rule covers any path, so an undeclared protocol: grpc route can open an unauthenticated hole inside a bearer anchor — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/AnchorRules.java:145-190
   - QR-038 (MEDIUM) — Origin allowlists (WebSocket, CORS, CSRF trusted_origins) are not held to the documented exact-origin form; 'null' is accepted and trusted — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/ProtocolRules.java:113-118; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/HeaderRules.java:156-159; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/quarkus/BffRuntimeProducer.java:639-640
   - QR-039 (MEDIUM) — An oidc block without a recognised session.mode or redirect_uri passes boot and the offline check, and every require: session route then fails at request time — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/AuthRules.java:145; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/AnchorRules.java:380; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/quarkus/BffRuntimeProducer.java:491-493,603-617; api-she
   - QR-080 (LOW) [verdict: known] — The passthrough + loopback-proxy combination, where clients choose their own forwarded address, only logs a WARN rather than being refused — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/EdgeRules.java (validatePassthroughSourceCollapse); doc/configuration/security-and-edge-hardening.adoc:395-415
   - QR-100 (LOW) — Session keys that have no effect in the chosen mode are refused in some cases and silently accepted in others — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/OidcSessionRules.java
   - QR-119 (LOW) — Some refusing tests would still pass if a value were refused for the wrong reason — at api-sheriff/src/test/java/de/cuioss/sheriff/gateway/config/validation/rule/TerminalActionRulesRedirectTest.java:177,226,284; .../PortalRulesTest.java:138; .../OidcSessionRulesTest.java
   - QR-120 (LOW) — The rule-list contract test cannot notice a validateXxx rule method that was written but never registered — at api-sheriff/src/test/java/de/cuioss/sheriff/gateway/config/validation/BootValidationConcernMapContractTest.java
   - QR-186 (LOW) — An asset route may also declare an upstream block or a non-HTTP protocol, which the exclusivity rule does not catch — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/TerminalActionRules.java:91-170
   - QR-187 (LOW) — logout.final_redirect and post_logout_redirect_uri accept any scheme and any host — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/OidcClientRules.java; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/quarkus/BffRuntimeProducer.java — state at 748f7a59: #760 restricts the scheme of `logout.final_redirect`; any host stays allowed, and `post_logout_redirect_uri` is held to a path only.
   - QR-189 (LOW) — refresh.leeway_seconds has no bounds — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/OidcSessionRules.java; api-sheriff/src/main/resources/schema/gateway.schema.json
   - QR-190 (LOW) — Outdated statements in Javadoc and the contributor page (key-count mismatches and stale version citations) — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/ReservedPathRules.java:66,101; .../RouteMatchingRules.java; .../TokenValidationRules.java; doc/development/boot-validation-rules.adoc
   - QR-242 (INFO) [verdict: known] — An exact route on a reserved OIDC path is accepted although it is unreachable on the OIDC host — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/ReservedPathRules.java; .../PortalRules.java
   - Skills: pm-dev-java:java-core, pm-dev-java:java-security, pm-dev-java-cui:cui-logging
   - Persona: implementer
3. **Declared limits enforced at request time.** Fix every finding listed here, highest severity first; each fix carries the regression test named in the Standing Constraints.
   - QR-002 (HIGH) — Three documented security_filter limits (max_header_count, max_query_params, allowed_content_types) are accepted per route but never enforced at request time — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/assembly/SecurityPostures.java:304-337; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/pipeline/BasicChecksStage.java:159-172; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/pipeline/ThoroughChecksStage.java:155-235
   - QR-037 (MEDIUM) — An hsts block without max_age emits Strict-Transport-Security: max-age=0, which tells browsers to forget HSTS; a negative value is accepted — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/pipeline/SecurityHeadersStage.java:133-134; api-sheriff/src/main/resources/schema/gateway.schema.json ($defs/hsts); api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/HeaderRules.java
   - QR-041 (MEDIUM) — match.host is compared case-insensitively at boot but case-sensitively at runtime and its shape is unchecked, so a request can step off a host-narrowed route onto a weaker one — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/routing/RouteMatcher.java:206; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/RouteMatchingRules.java:159; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/request/EdgeRequests.java:99-106
   - QR-081 (LOW) — Two issuers with the same name or the same issuer value are accepted and one silently replaces the other in the readiness view — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/auth/TokenValidatorProducer.java:207; doc/configuration/authentication-and-oidc.adoc:192-193
   - QR-088 (LOW) — forward.set_headers accepts names/values that make every request on the route fail, and the failures feed the shared circuit breaker — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/upstream/UpstreamFailureMapper.java:84-113; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/ForwardingRules.java
   - QR-101 (LOW) — A header matcher that names only a header (no present flag, no value) is accepted and matches every request — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/routing/RouteMatcher.java:212-227; api-sheriff/src/main/resources/schema/endpoint.schema.json:227-239
   - QR-143 (LOW) — An empty allowed_paths or allowed_header_names list means 'no restriction', opposite to the forward lists and undocumented — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/pipeline/ThoroughChecksStage.java:347-349; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/model/SecurityFilterConfig.java; doc/configuration/security-and-edge-hardening.adoc:61-67
   - Skills: pm-dev-java:java-core, pm-dev-java:java-quarkus, pm-dev-java:java-security
   - Persona: security-expert
4. **Configuration model, topology, tests and reference documentation.** Fix every finding listed here, highest severity first; each fix carries the regression test named in the Standing Constraints.
   - QR-064 (MEDIUM) — Several values the boot refuses pass the offline check, and its 'NOT CHECKED' list that claims to name every such refusal does not name them — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/ConfigValidationCommand.java:120-178; doc/user/offline-config-validation.adoc:210-211; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/assembly/SecurityPostures.java:316
   - QR-070 (LOW) — management.tls.enabled given through a placeholder binds but has no effect on the listener's TLS bucket selection — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/NeutralPolicyConfigSource.java:291-311
   - QR-087 (LOW) — A malformed unicode escape in topology.properties escapes the error reporting as a raw exception instead of a located ConfigError — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/topology/TopologyResolver.java:176-187
   - QR-107 (LOW) — Several boot and runtime WARN LogRecords have no test that would notice their removal — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/ConfigLogMessages.java; .../ApiSheriffLogMessages.java; .../bff/BffLogMessages.java
   - QR-140 (LOW) — The resolved upstream address is checked less than the documentation ('validated and decomposed') claims — at api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/topology/TopologyResolver.java:266-286; doc/user/environment-variable-overrides.adoc:244-245
   - QR-145 (LOW) — Several small documentation and Javadoc errors in the configuration area — at doc/security-threat-model.adoc:51; doc/variants/01-base-gateway.adoc:148-149; api-sheriff/src/main/resources/schema/endpoint.schema.json:343; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/model/{SecurityDefaultsConfig,SecurityFilterConfig}.java; api-sheriff/src/main/java/de/cuioss/sheri — state at 748f7a59: the cui-http version in the threat model is corrected; the variant page still promises `TOPOLOGY_APP1` and the schema still says "Accepted and ignored".
   - QR-185 (LOW) — validation-rules.adoc reads as the full boot-rule list but omits many refusals and states three rules wrongly, and claims every rule stops the boot although several only WARN — at doc/configuration/validation-rules.adoc:8 — state at 748f7a59: #767 corrected the `auth` and `token_validation` entries; `validation-rules.adoc:8` still says that every rule stops the boot.
   - QR-228 (INFO) — Repository and build contract tests live in the configuration test package, inflating its apparent size — at api-sheriff/src/test/java/de/cuioss/sheriff/gateway/config/ (AdrOrdinalUniquenessContractTest, AdrRecordLengthContractTest, BuildGateCoverageContractTest, ReactorModuleListContractTest, ReleaseGuardPinDocsContractTest, ReviewerRosterDocsContractTest, SurefireForkGroupContractTest)
   - Skills: pm-dev-java:java-core, pm-dev-java:java-security, pm-dev-java-cui:cui-logging, pm-documents:ref-asciidoc, pm-documents:ref-documentation
   - Persona: implementer
5. QR-046, publish wiring (operator decision of 2026-12-29, handle-open item 4; residue of the PLAN-06 landing, #763): a project that inherits api-sheriff-build-parent and runs deploy publishes to Maven Central, because cui-parent-pom declares the central-publishing-maven-plugin as a build extension and build-parent/pom.xml leaves skipPublishing unset so that the parent itself publishes; PLAN-06 documented it (doc/user/downstream-parent.adoc, the warning on mvn deploy; build-parent/pom.xml, the comment on skipPublishing) and changed no wiring. Make publishing opt-in for an inheriting project, so that its deploy does not reach Maven Central by default. HYPOTHESIS, confirm by a build before the fix: the parent can switch publishing off for inheritors and still publish itself (not tried by the orchestrator). No release, no deploy to a real repository and no change of a release version is part of this deliverable; the proof is the effective POM of the parent and of an inheriting project. If the hypothesis is refuted, change no wiring, keep the documented warning and name the refutation and its build in the landing. Correct the user page and the POM comment to the resulting state.
   - Skills: pm-dev-java:java-core, pm-dev-java:java-security, pm-documents:ref-asciidoc
   - Persona: implementer
6. Residue of the PLAN-08 landing (#767, 810d1444): the boot rules QR-061 recommends and the statements that are untrue without them. (a) QR-061, code half: add ConfigValidator rules that refuse a gateway.yaml without token_validation and an oidc.issuer that is not among token_validation.issuers. Today the first is refused by TokenValidatorProducer.gatewayTokenValidator (about line 195) with a plain GatewayException and not by --validate-config, and the second, by reading and not by a run, starts and fails each login at the callback with 400. Confirm the second by a run before the fix. Re-check the recommendation against tests and sample configurations that carry no token_validation. (b) doc/user/operations.adoc (An invalid configuration stops the boot) and doc/LogMessages.adoc (row ApiSheriff-200: every boot refusal arrives as entries of this record) say that every refusal is logged as ApiSheriff-200 and then ApiSheriff-201; the refusals TokenValidatorProducer raises itself are not. State what holds after (a), with the refusals that stay outside. doc/user/offline-config-validation.adoc lists token_validation under what the offline check cannot see: move it. (c) The Javadoc of quarkus/GatewayReadinessCheck (about line 81) says a gateway without token_validation reports JWKS as not-applicable; such a gateway does not start. Correct it, and remove the branch if nothing can reach it
   - Skills: pm-dev-java:java-core, pm-dev-java:java-quarkus, pm-dev-java:java-security, pm-documents:ref-asciidoc
   - Persona: implementer

**Done when:**

- For every HIGH and MEDIUM finding listed, a regression test fails at `f77c0834` and passes at the head; it has a positive and a negative case.
- For every LOW and INFO finding listed, the named behaviour or statement is corrected, with a test where the finding is about behaviour.
- A finding that does not reproduce at the head is reported in the landing message with the file and line that shows it, and is not silently dropped.
- `verify -Ppre-commit` and `verify` are green through the executor, and the tree carries no unattributed gate churn.
- The pull request's open Sonar read at the head lists zero new-code issues and zero hotspots left to review, with the rules left open named. A failed read is recorded as `unknown`, never as `0`.
- The landing message lists every finding id of this spec with one of: fixed (commit), not reproducible (evidence), deferred (reason and owner).
- Deliverable 5: the effective POM of an inheriting project shows publishing switched off by default and the effective POM of api-sheriff-build-parent itself shows it on, each read from a run and guarded by a test that turns red when the default is removed; doc/user/downstream-parent.adoc and the comment in build-parent/pom.xml state the resulting behaviour. Or, when the hypothesis is refuted: no wiring changed, and the landing names the build that refuted it.
- A gateway.yaml without token_validation and one whose oidc.issuer is not among the issuers are each refused by the boot and by --validate-config with ApiSheriff-200 entries, shown by a test that fails before the fix, with a valid configuration as the control. operations.adoc, LogMessages.adoc, offline-config-validation.adoc and the readiness Javadoc state which refusals carry ApiSheriff-200 and which do not.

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

- OBSERVED: QR-002 — Three documented security_filter limits (max_header_count, max_query_params, allowed_content_types) are accepted per route but never enforced at request time — confirmed by the adversarial verification of the review at `1547a67d`; read at `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/assembly/SecurityPostures.java` § `QR-002`
  - verdict: corroborated | checked_at: 748f7a59 | by: quality-report-2026-12/cleanup | rescoped: n/a | evidence: archive/quality-report/findings.adoc carries the verdict; the site still shows it at 748f7a59 (BasicChecksStage.java:155-173)
- OBSERVED: QR-004 — Anchor coverage is certified on a normalised prefix but the runtime matches the raw prefix, so a trailing- or missing-slash covering route leaves the bare namespace to a broader public route — confirmed by the adversarial verification of the review at `1547a67d`; read at `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/AnchorRules.java` § `QR-004`
  - verdict: corroborated | checked_at: 748f7a59 | by: quality-report-2026-12/cleanup | rescoped: n/a | evidence: archive/quality-report/findings.adoc carries the verdict; the site still shows it at 748f7a59 (RouteMatcher.java:170, AnchorRules.java:268-277)
- OBSERVED: QR-005 — A blank asset.directory boots and serves the process working directory, which in the shipped image holds the config and certificate mounts — confirmed by the adversarial verification of the review at `1547a67d`; read at `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/TerminalActionRules.java` § `QR-005`
  - verdict: corroborated | checked_at: 748f7a59 | by: quality-report-2026-12/cleanup | rescoped: n/a | evidence: archive/quality-report/findings.adoc carries the verdict; the site still shows it at 748f7a59 (TerminalActionRules.java:389, AssetSources.java:70-77)
- OBSERVED: all 38 findings listed under Deliverables carry a verification verdict (confirmed, corrected, known or unsettled, flagged per item where not confirmed) recorded at `1547a67d` — read at `.plan/orchestrator/quality-report-2026-12/archive/quality-report/findings.adoc` § `QR-NNN` and `.plan/orchestrator/quality-report-2026-12/archive/quality-report/method-and-coverage.adoc`
  - verdict: corroborated | checked_at: 748f7a59 | by: quality-report-2026-12/cleanup | rescoped: n/a | evidence: 38 finding ids, each with an entry in the archived report; counted by a read-only leaf
- OBSERVED: `f77c0834` differs from `1547a67d` only by the eight report files, which have since been moved into this epic's `archive/quality-report/` — read at `git diff --stat 1547a67d f77c0834`
  - verdict: corroborated | checked_at: 748f7a59 | by: quality-report-2026-12/cleanup | rescoped: n/a | evidence: git diff --name-only 1547a67d f77c0834: 8 files under doc/quality-report/
- HYPOTHESIS: each finding still reproduces at the head the plan starts from — confirm/refute at the first file and symbol each finding names in its Deliverables line (verify-at-outline)
  - verdict: corroborated | checked_at: 748f7a59 | by: quality-report-2026-12/cleanup | rescoped: n/a | evidence: a read-only leaf read all 38 at 748f7a59: all reproduce, QR-145, QR-185 and QR-187 in part (noted at the item); re-read by the orchestrator: QR-002, 004, 005, 025, 026, 036, 037, 038, 039
- HYPOTHESIS: the recommendation recorded for each finding is the right fix — confirm/refute at `.plan/orchestrator/quality-report-2026-12/archive/quality-report/findings.adoc` § `QR-NNN` Recommendation against the implementing source (verify-at-outline)
  - verdict: unverifiable | checked_at: 748f7a59 | by: quality-report-2026-12/cleanup | rescoped: n/a | evidence: confirmed only by the fix and its test

## Expected Surface

- OBSERVED: `api-sheriff/src/main/docker/Dockerfile.native`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/ConfigValidationCommand.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/asset/DirectoryAssetSource.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/auth/AuthenticationStage.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/auth/TokenValidatorProducer.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/ConfigLogMessages.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/NeutralPolicyConfigSource.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/RouteTableBuilder.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/load/`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/model/`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/topology/TopologyResolver.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/AnchorRules.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/AuthRules.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/EdgeRules.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/ForwardingRules.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/HeaderRules.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/OidcClientRules.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/OidcSessionRules.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/ProtocolRules.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/ReservedPathRules.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/RouteMatchingRules.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/TerminalActionRules.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/assembly/AssetSources.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/assembly/SecurityPostures.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/request/EdgeRequests.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/upstream/UpstreamFailureMapper.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/pipeline/BasicChecksStage.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/pipeline/SecurityHeadersStage.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/pipeline/ThoroughChecksStage.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/quarkus/BffRuntimeProducer.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/routing/RouteMatcher.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/tls/MtlsServerCustomizer.java`
- OBSERVED: `api-sheriff/src/main/resources/schema/endpoint.schema.json`
- OBSERVED: `api-sheriff/src/main/resources/schema/gateway.schema.json`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/ConfigValidationCommandTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/asset/DirectoryAssetSourceTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/auth/AuthenticationStageTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/auth/TokenValidatorProducerTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/config/`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/config/model/`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/edge/assembly/`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/edge/upstream/UpstreamFailureMapperTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/pipeline/BasicChecksStageTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/pipeline/SecurityHeadersStageTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/pipeline/ThoroughChecksStageTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/quarkus/BffRuntimeProducerTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/routing/`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/tls/MtlsServerCustomizerTest.java`
- OBSERVED: `doc/configuration/authentication-and-oidc.adoc`
- OBSERVED: `doc/configuration/security-and-edge-hardening.adoc`
- OBSERVED: `doc/configuration/validation-rules.adoc`
- OBSERVED: `doc/development/boot-validation-rules.adoc`
- OBSERVED: `doc/security-threat-model.adoc`
- OBSERVED: `doc/user/environment-variable-overrides.adoc`
- OBSERVED: `doc/user/offline-config-validation.adoc`
- OBSERVED: `doc/variants/01-base-gateway.adoc`
- HYPOTHESIS: `doc/LogMessages.adoc` [append]
- OBSERVED: `build-parent/pom.xml`
- OBSERVED: `doc/user/downstream-parent.adoc` [append]
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/quarkus/BuildParentContractTest.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/ConfigValidator.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/TokenValidationRules.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/quarkus/GatewayReadinessCheck.java`
- OBSERVED: `doc/user/operations.adoc`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/LimitRules.java`
- HYPOTHESIS: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/auth/`
- HYPOTHESIS: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/tls/`
- HYPOTHESIS: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/bff/`
- HYPOTHESIS: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/asset/`
- HYPOTHESIS: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/edge/`

## Dependencies and Sequencing

- Depends on: PLAN-10
- Overlaps with: other plans of this epic on `doc/security-threat-model.adoc` and `doc/LogMessages.adoc` (appends), and where named in the workstream charter.
- Builds on PLAN-10: it rewrites the canonical-path refusals of `ReservedPathRules` and `PortalRules`, adds the `allowPathParameters` component to `SecurityConfigurations`, and documents that `allowed_header_names` / `blocked_header_names` read `_` and `-` as one character. QR-143 adds the meaning of an empty list to that text, and QR-190 and QR-242 are re-read against the changed rules.
- Adjacent to: QR-022, QR-023 and QR-040 (token validation) and the fifteen session findings in code Token Sheriff 0.9.11 replaces are owned by the epic `api-sheriff-tokensheriff-dedup` (PLAN-05 there), not by this epic.

## Hand-Off Command

```text
/land-spec .plan/orchestrator/quality-report-2026-12/plans/PLAN-03-configuration-fail-closed.md
```

Append `effort=<level>` to name the effort. The queue row's lane is `runbook`.

## Write-Boundary

The plan implementing this spec touches only its own repository source and tests. It creates and edits
NO file under `.plan/orchestrator/` other than its own `inbox/{sender}-{seq}` message. The orchestrator
owns every other ledger write. The plan reports its outcome through its PR and its inbox message. See
`persona-plan-orchestrator/standards/orchestration-model.md` § Ledger Write-Boundary.
