envelope_version=1
sender_type=plan
sender_id=rb-08-documentation-threat-model-adr
epic=quality-report-2026-12
kind=landing
created=2026-12-30T02:51:44Z

```landing-facts
schema=landing-facts/1
plan_id=rb-08-documentation-threat-model-adr
epic=quality-report-2026-12
pr=#768
merge_state=merged
cleanup_owed=false
deliverables_total=6
deliverables_done=6
total_tokens=unknown
harness=claude
model=claude-fable-5-2
effort=not-named
plugin_version=0.1.2351
steps=setup:done,implement:done,build-gate:done,self-review:clear,pr:done,reviews:done,merge:done
unresolved_review_threads=0
review_body_findings_total=11
review_body_findings_handled=11
sonar_open_new_issues=0
```

# Landing: PLAN-08 documentation, threat model and ADR corpus

The plan landed in two pull requests, because the change passed the 100 files CodeRabbit reviews:

- #767, merge commit `810d1444` (89 files): all deliverables except ten ADR header comments.
- #768, merge commit `84e18646` (20 files): the ten header comments (rest of QR-223) and places with
  the same pattern as findings of part 1.

Documentation and comments only; no behaviour changed. The work commits are `5f274987` (main work),
`6834874d` (self-review), `ccbf6227` and `9f67f8fb` (review of #767), `5e6a7a53` and `c3748b3f` (#768).
The post-merge runs of `810d1444` on `main` are green (Maven Build, Integration Tests, Demo Client E2E,
Config Validation, Scorecard). The runs of `84e18646` are green too, the snapshot deployment included.

## Deliverables

Each finding id: fixed (commit), not reproducible (evidence) or deferred (reason, owner).

### D1 Threat model and FAPI status (QR-193, 195, 199, 201, 202)

- QR-193 fixed `5f274987`: GW-01 PARTIAL narrowed, GW-06 PARTIAL for punycode only
  (`SniFrontListener.java:663`), BFF-13 gap removed (`CallbackEndpointTest` 433-473), "Gaps to close"
  rewritten.
- QR-195 fixed `5f274987`: `fapi_status.adoc` and BFF-14 (`BffUnboundTokenResponseIT`).
- QR-199 fixed `5f274987`: status legend, STRIDE table, BFF-21, BFF-07, GW-12.
- QR-201 fixed `5f274987` for GW-05, GW-11, BFF-01, 03, 04, 05, 06, 10, 11, 12, 13. For GW-07 and GW-10
  not reproducible: the cited tests exist and assert what the entry says.
- QR-202 fixed `5f274987`: new entries `gw-07-slow-upstream`, `gw-17` (web cache deception), `gw-18`
  (supply chain), `gw-19` (key and certificate material at run time), all PARTIAL, with matrix and
  STRIDE rows.

### D2 Configuration reference, architecture, diagrams (QR-071, 072, 147, 149, 150, 153, 154, 198, 203, 230, 246)

- QR-071 fixed `5f274987` (authentication reference; `EventType.java:54` is never emitted) and
  `5e6a7a53` (`event-categories-and-consumers.svg`). The `LogMessages.adoc` part is not reproducible.
- QR-072, 147, 149, 150, 154, 198, 203, 230 fixed `5f274987`.
- QR-153 fixed `5f274987` (configuration, environment overrides, `tls-scenarios`, sample `gateway.yaml`
  comment, `doc/README` rows).
- QR-246 fixed `5f274987` (`context-path-verification.adoc`, `maven.yml:16` comment,
  `features-analysis.adoc`, `terminal-actions-and-protocols.adoc`). The parts on `AGENTS.md` (step 8,
  CI matrix, Javadoc rule) are not reproducible at head.

### D3 User and operator guides (QR-028, 061, 146, 148, 151, 152, 155, 200, 229)

- QR-028 fixed `5f274987`: descriptor limit and request-head timeout stated in README, user README,
  container image and compose pages.
- QR-061 fixed `5f274987` in the documentation: `token_validation` is needed at every boot
  (`TokenValidatorProducer.java:169-201`); a wrong `oidc.issuer` fails each login at the callback with
  400 (`CallbackEndpoint.java:443-452`). The validator rule the finding recommends is code: deferred,
  owner epic `quality-report-2026-12`.
- QR-146, 148, 152, 229 fixed `5f274987`.
- QR-151 fixed `5f274987` (user pages) and `5e6a7a53` (ADR-0039, `HealthProbe` Javadoc).
- QR-155 fixed `5f274987`: new `doc/user/operations.adoc`.
- QR-200 fixed `5f274987` (Vert.x 5.2.3 class names, read by `javap`; version-free wording) and
  `5e6a7a53` (management limits: seven keys under Quarkus 4.0.2.1, `AccessLogLines`). `pom.xml:103-108`
  and ADR-0062 not reproducible.

### D4 ADR corpus (QR-021, 125, 126, 127, 128, 129, 131, 132, 133, 134, 221, 222, 223, 224)

- QR-021 **reproduces in code** (`SourceKeyResolver.java:124,159-165`, `SourceGate.java:241-277`): a block
  or delay acts per source and folded host, so it shows which host names routes declare. Documented in
  ADR-0076, GW-16 and `edge-security.adoc` (`5f274987`, `ccbf6227`, `9f67f8fb`). The code fix is deferred,
  owner epic `quality-report-2026-12`.
- QR-125, 126, 127, 129, 134, 222, 224 fixed `5f274987`.
- QR-128 fixed `5f274987` in ADR-0010; the code has no 512 KiB bound in `NeutralPolicyConfigSource`
  (residue).
- QR-131: green/red statement fixed `5f274987`; the JVM image part is not reproducible (ADR-0001:29).
- QR-132 fixed `5f274987` in the repository (`doc/README`, `.env`).
  `.plan/orchestrator/api-sheriff-0-3-0/workstreams/WS-02-management-plane-introspection.md:15` cites
  the removed ADR-0002: deferred, owner orchestrator (outside the write boundary of a plan).
- QR-133 fixed `5f274987` (ADR-0009, 0018, 0020, 0033, 0043); the `ResponseStage` citation could not be
  mapped to a line and is left.
- QR-221 fixed `5f274987` by regrouping the headings of ADR-0086, 0087, 0088. No test holds the heading
  skeleton.
- QR-223 fixed `5f274987` (0062, 0064, 0070, 0087 and eight header comments) and `5e6a7a53` (ten header
  comments; dates out of ADR-0005, 0024, 0035, 0089). `grep -l "CLAUDE.md" doc/adr/*.adoc` finds
  nothing. Issue numbers in ADR-0003, 0063, 0074, 0082 are left (residue).

### D5 Agent instructions and developer documentation (QR-196, 197, 204, 205)

- QR-196 not reproducible: `.claude/skills/run-integration-tests/SKILL.md:94` matches
  `GatewayReadinessCheck.java:269-275`. The payload list in the skill was completed.
- QR-197 not reproducible: `AGENTS.md:63-70`, `CLAUDE.md:3,35-36`. The module list of the developer
  README was completed.
- QR-204 fixed `5f274987` (`bff-session.adoc`, `compose-sample.adoc`, `integration-test-topology.adoc`,
  `build-gate-discipline.adoc`).
- QR-205 fixed `5f274987` for `epic-closeout`; the release step is not reproducible
  (`release.yml:1123`, `:726`).

### D6 Residue of PLAN-05 (QR-164 rest, QR-244, FORMAT_VERSION, ADR-0073)

- Fixed `5f274987`: `UserInfoEndpoint.java`, `edge/reserved/package-info.java`, `GatewayEdgeRoute.java`,
  `doc/development/README.adoc`, ADR-0018 (`CookieKeyMaterial.java:201-229`), ADR-0073
  (`ScopedEngineFlows.java:312-359`); `LoginInitiationEndpoint.java:33` in `6834874d`.
- The search for the old wording finds no further place. The remaining hits are correct: the cap key
  of server mode, the activity cookie's own `FORMAT_VERSION 2`, `CookieKeyMaterial.java:64`.

### Done when

1. Met as listed above.
2. `asciidoc verify-links` over `doc/`: 541 links, 0 broken. `asciidoc validate --baseline-ref
   origin/main` on every changed page: 0 new errors.
3. Sonar at the final head of each part: 0 open issues, 0 hotspots, `count_status: confirmed`, quality
   gate OK (#767 at `9f67f8fb`, #768 at `9085a667`).
4. This section.
5. See D6.

## Hypotheses

The spec's findings were treated as hypotheses and read against the code at head. Refuted: QR-196,
QR-197, and parts of QR-071, 131, 200, 201, 205, 246 (evidence above). Confirmed by a run of `javap`
rather than by reading: the Vert.x 5.2.3 handshake classes and the seven management-listener options
of `quarkus-vertx-http` 4.0.2.1.

## Findings

- QR-021 is a live disclosure, not a documentation error (see D4).
- CodeRabbit, major, on GW-17: a relayed response the gateway sets a cookie on keeps the upstream's
  cache-targeted fields (`CDN-Cache-Control`, `Surrogate-Control`, `Edge-Control`); `TerminalDispatch`
  strips them on the failed-relay answer only. Documented as not controlled; the filter is code.
- `EventType.AUTH_WEAKENED` is declared and never emitted.
- Quarkus 4 applies `max-query-parameters` to the management listener; the key is unset on both
  listeners and no test pins it. Tracked by the operator in epic `api-sheriff-0-3-0`
  (`inbox/operator-001.md:35`).
- The quality gate rewrote the imports of 138 files neither branch touches, in each of its runs.
- PLAN-02 (#764) changes behaviour part 1 states. That session corrected the GW-05 status sentence in its merge (an asset origin 302 is answered 502) and reports no other stale statement; nobody else re-read part 1 against #764.

## Decisions taken without asking

- Review-body findings: my count is 11 (ten in #767, one in #768), each the same finding as an inline
  thread. `review-gate` counted 10 for #767 and 0 for #768.

- Split into two pull requests after the self-review (98 files plus follow-on files).
- Executor 0.1.2351 against lane 0.1.2358: continued, as the runbook allows.
- Commits carry the attribution lines of the session, not the plan-marshall trailer.
- Root `README.adoc` keeps two validator errors that predate the change (`:toc: macro` for GitHub
  instead of `:toc: left`, no `:sectnums:`).
- Declined review findings, each answered in its thread: contract tests for the schema and the module
  inventory, the ordinal-gap list of `doc/README` (#767); one inventory instead of two for the
  management limits (#768).
- Commits no reviewer saw as a whole: `ccbf6227` and `9f67f8fb` of #767 (`9f67f8fb` was verified by
  CodeRabbit in its thread). Of #768 no reviewer saw the head `9085a667`, which adds only the merge of `main` (#764) to the reviewed `c3748b3f`.
- Sourcery reviewed neither part (monthly quota; optional).
- #768 was held until #764 of PLAN-02 had merged, at the request of that session.
- For #767 the plain `verify` ran on `be8ae15c`; the two commits after it change `*.adoc` and one
  comment in a compose-sample `gateway.yaml`, so no further local build ran. One wait was a `sleep`,
  against the runbook.

## Questions asked

None.

## Residue

Code, owner epic `quality-report-2026-12` unless named:

- QR-021 fix; `ConfigValidator` rules for a missing `token_validation` and an `oidc.issuer` outside
  the issuers (QR-061).
- Cache-targeted fields on cookie-bearing relays (GW-17).
- `EventType.AUTH_WEAKENED` unused; three `package-info.java` without `@NullMarked` (ADR-0033);
  `NeutralPolicyConfigSource` without the 512 KiB bound (ADR-0010).
- Compose files without `ulimits.nofile`; the sample nginx without `client_header_timeout`.
- Comments: `ConfigLogMessages.java:494` and `OidcSessionRules.java:380-381` ("serves no back-channel
  path"), `GatewayEdgeRouteBffWiringTest.java:156` ("now registers"), `InboundStreamWindow.java:170`
  ("Vert.x 4.5", needs a reading of the Vert.x 5 ping code), `GatewayReadinessCheck` Javadoc on
  `token_validation`.
- No test compares the management-limits list with Quarkus, the ADR heading skeleton, or the schema
  and module inventories.
- Issue numbers in ADR-0003, 0063, 0074, 0082.
- Orchestrator: the ADR-0002 citation in epic `api-sheriff-0-3-0` (QR-132).

What the runbook missed: see the message to the user at the end of the run.
