# PLAN-36: Closing Fix and Cleanup Pass — Every Open Finding of the Epic, Then Close

epic: kidicap-gateway-requirements
workstream: WS-04

> Staged plan spec — one shippable unit of work, ready for `/plan-marshall` hand-off.
> Lives at `plans/PLAN-36-closing-fix-and-cleanup-pass.md` and is queued as one row file, `queue/PLAN-36.json`,
> in the epic ledger. Once the landing is reconciled the pair is relocated to
> `plans/archive/` and `queue/archive/`.
> The orchestrator EMITS the command below; it never launches the plan inline.
> This spec is SELF-SUFFICIENT: the emitted command is a one-line pointer and carries no brief, so every
> per-plan carry is authored here and nowhere else.
> Staged 2026-12-01 on the operator's word ("Create / stage a final follow-up plan with all open issues"),
> from the `analyze` of PLAN-20's landing (`landings/PLAN-20.md`) and the epic ledger's open defects and
> watches, the due fix plan of 2026-11-23 and 2026-11-30, and the approved cleanup of 2026-11-27.

## Objective

Land, in one plan, every fix the epic still owes: the two real gaps PLAN-20's landing left (the RFC 9470 browser
leg never checks the result it merges, and the headline refresh-first leg is unreachable and unproven on the
shipped stack), its not-shown leads, the PLAN-26, PLAN-33, PLAN-34 and PLAN-35 residue, the approved cleanup
(unused dependency, five-fold Cookie parse, CIDR and trust-all duplicates), the breaker-identity ADR, the decided
per-request access log, and the unstable `verify -Ppre-commit` gate. When it lands the epic's charter
(AS-1..AS-14 and downstream messages 001-013) is complete and its ledger carries no open defect that has a fix.
Nothing here is a feature the downstream asked for, except the access log, which the operator decided on its own.

## Deliverables

> **Split-or-proceed rationale (recorded 2026-12-01).** The template presumes a split near six deliverables. This plan
> proceeds unsplit with 11 of the 12 authorized: the operator decided on 2026-11-30 that ONE fix plan carries the backlog
> (about 13 items, over the standing rule's threshold of 10) plus the approved cleanup, grouped to stay under the
> 12-deliverable cap, and chose "one last fix-and-cleanup plan, then close" for the epic. One slot is held for a finding the
> outline surfaces. See `## Decisions` 2026-12-01.

> **Hand-off order is load-bearing.** Deliverable 1 changes whitespace in about 400 files; it lands FIRST so that every
> other deliverable's diff is read against a tree the gate no longer rewrites. Attribute every changed path after each
> `verify` per `doc/development/build-gate-discipline.adoc` (the three mechanisms), and revert unrelated churn.

1. **Make `verify -Ppre-commit` idempotent on `main`.** MEASURED 2026-11-27 at base `ea109224` (== `origin/main`, tree clean before)
   by PLAN-20: the gate exits 0 after 1066 s and leaves **397 files dirty** (175 `api-sheriff/src/main`, 222 `api-sheriff/src/test`;
   397 one-blank-line deletions, 0 insertions), every one attributed to `org.openrewrite.java.OrderImports` (mechanism 1 of
   `doc/development/build-gate-discipline.adoc`). Settle the cause at outline: drift that one formatter pass clears, or a recipe whose
   order disagrees with what is committed (then fix the recipe configuration, not the files). Done-when: a SECOND `verify -Ppre-commit`
   on the fixed tree leaves `git status --porcelain` empty. The change is whitespace-only over more than 150 files: the outline decides
   with the operator between (a) a separate formatter pull request carrying the `skip-bot-review` label (the #608 precedent), merged
   first, after which this deliverable reduces to the idempotence check, and (b) one commit inside this plan's pull request. The
   formatter pull request is the operator's to word; this plan does not open it unasked.
   - Skills: pm-dev-java:java-core, plan-marshall:ref-code-quality
   - Persona: implementer
2. **Verify the result of the RFC 9470 browser step-up before merging it into the session (PLAN-20 L2-1, major).** The `AUTHENTICATION`
   widening record (`StepUpCoordinator` :218) carries no demanded `acr_values` or `max_age`; `CallbackEndpoint.completeWidening` (:535-550)
   merges whatever ID token returns and answers the completion page `completed`; `StepUpResultVerifier` (engine 0.9.10) is referenced
   nowhere in `api-sheriff/src`, `doc` or `integration-tests`, although the 2026-11-22 spec banner and the closed TokenSheriff audit both
   said PLAN-20 wires it. Carry the demanded values on the record, verify the grant with the engine's verifier BEFORE the merge, and on a
   non-satisfying `acr` or a stale `auth_time` refuse: session unchanged, the refusal completion page, one WARN (derive the next free
   `ApiSheriff-NNN` at write time; 156 at `52e895a1`). A test must go red when the verifier call is removed: a non-satisfying `acr`, a stale
   `auth_time` and a satisfying grant, at unit level and at the edge. Do NOT reopen the decision that a widening keeps no live `acr`
   (PLAN-20 TASK-30, operator-kept 2026-12-01): the verifier reads the NEW ID token, not the stored `acr`. ADR: amend ADR-0086 (do not
   renumber), and carry the surface into `doc/security-threat-model.adoc` and `doc/LogMessages.adoc`.
   - Skills: pm-dev-java:java-core, plan-marshall:ref-code-quality, pm-dev-java:java-quarkus, pm-dev-java:java-security
   - Persona: security-expert
3. **Settle the four not-shown leads of PLAN-20's upstream leg (L3-5 .. L3-8): each is pinned by a test or recorded as no defect with its reason.**
   (a) `TerminalDispatch` :290 and :305: a non-`GatewayException` out of `decideUpstreamAnswer` or `decideReplayedAnswer` leaves the held
   challenged or replayed `HttpClientResponse` unreleased, and the held response is unpaused and unbounded while a blocking token-endpoint
   refresh runs; release it on every exit and decide the bound. (b) `TerminalDispatch` :304: the replay's fresh `BodylessMethodWatch` is
   armed, but `abortAction` resets the first (discarded) attempt, so a late body byte or a client departure during the replay window is not
   acted on; wire the abort to the attempt in flight or record why the timeout-only detection is enough. (c) `UpstreamStepUp` :391: a bare
   RFC 9470 challenge naming neither `acr_values` nor `max_age` yields `step_up_url` `<path>?`, which `StepUpEndpoint` reads as the route
   trigger, so the popup gets a 302 and no `postMessage`; answer such a challenge without a dead URL or give the URL an explicit trigger
   (first read whether the engine parser returns a challenge for a bare header). (d) `TerminalDispatch` :295: a challenge answered while a
   large body is still streaming throws through `answerInstead` outside `dispatchMarkingUnreadBody`, so no `ConnectionRetirement` mark is made;
   pin it with an edge test that streams a large body (the existing tests send a small one) and settle the mark.
   - Skills: pm-dev-java:java-core, plan-marshall:ref-code-quality, pm-dev-java:java-quarkus
   - Persona: implementer
4. **The refresh-first leg: reachability decision, then an honest proof (PLAN-20 L1-1 and L2-2, both major).** On the shipped stack `S = A` after a
   login, a widening sets both to the grant and a scope-driven refresh only removes from `S`, so a challenged scope inside `S` is always inside
   `A` and takes the terminal-403 branch (`UpstreamStepUp` :277); the refresh-and-replay leg runs only if an IdP's NON-scope-driven refresh narrows
   `A` (`TokenRefreshCoordinator` :1089), and acceptance row (a) has no Keycloak IT (`BffUpstreamStepUpIT` says so). ⛔ **This is the operator's
   decision at outline, not an assumption:** (i) keep the leg, prove row (a) with an IT against a scripted token endpoint that returns a narrowed
   grant (preferred if the IT infrastructure can host one without a new dependency), (ii) keep it with the unit proof and state in
   `doc/user/bff-session.adoc` and ADR-0086 that it runs only on such an IdP, or (iii) delete the leg and its tests (the pre-1.0 rule: unreachable
   code goes) and retire row (a) with the reason recorded in ADR-0086. Whichever is chosen, the documents say what is true and a test goes red
   if the chosen behaviour changes.
   - Skills: pm-dev-java:java-core, plan-marshall:ref-code-quality, pm-dev-java:java-quarkus, pm-dev-java:junit-integration
   - Persona: implementer
5. **Production hygiene in the token, JWKS, readiness and error paths.** (a) `TokenValidatorProducer.gatewayTokenValidator()` is `@Produces
   @ApplicationScoped` with no `@Disposes` (no `@Disposes` exists in `api-sheriff/src/main`), so the shared validator, which implements
   `Closeable` at tag 0.9.10, is not closed at shutdown; add the disposer and a test (not checked: whether a Quarkus extension already closes it).
   (b) `RetryingJwksLoader.publishRefreshed` (PLAN-35 L3-2): if closing the older retired delegate throws, the delegate just replaced stays in the
   retired slot with no retirement scheduled, not closed, its background refresh running until the next publication or `close()`; close or schedule
   it on that path, with a test whose seam throws. (c) `RetryingJwksLoader.recordOutcome` stamps the retry's time, not the library's load time
   (PLAN-35 L3-6, lead): decide and pin. (d) `SessionAuthenticationStage` answers Accept-negotiated 401 and 403 without `Vary: Accept` (:370, :448
   at `3e530b3e`): seed it through `SecurityHeadersStage.addVary`, as `ErrorResponseWriter` does for every HTML-eligible exit. (e)
   `GatewayReadinessCheck` :228 reads `discoveryState.get().state()` outside the redacting catch (PLAN-34 L3-2, lead): move it inside, or show a
   throw is unreachable. (f) a back-channel logout token for an issuer whose key set is loading can be held up to 5 s on an unauthenticated
   endpoint (PLAN-34 L3-4, lead; admission bounds not shown): bound it or record the bound that exists.
   - Skills: pm-dev-java:java-core, plan-marshall:ref-code-quality, pm-dev-java:java-cdi, pm-dev-java:java-quarkus
   - Persona: implementer
6. **Tests that go red, and the run the PLAN-20 merge skipped.** (a) One shared test fixture that closes every `TokenValidator` a test builds
   (19 api-sheriff test files build one without closing it or disabling the access-token cache; 10 of 18 files re-read 2026-11-27 have no close,
   `@AfterEach` or `@AfterAll`). (b) The three PLAN-34 gaps: a test goes red if the iss-consistency leg of the refresh verifier changes, if either
   `BffRuntimeProducer` binding changes (`VerifiedLogoutToken.of(validator.verifySignature(...))`, `getRawClaims(...validateRefreshedIdToken(...))`),
   or if the discovery TTL and grace constructor wiring changes. (c) Weak LogAsserts: `ApiSheriff-154`, `ApiSheriff-147` and `ApiSheriff-155` are
   matched only by their self-resolved identifier or by text built from the record's own template (`UpstreamStepUpTest` :280, :313, :333;
   `RpInitiatedLogoutTest` :145); pin each by its literal number so a renumber turns the test red (the cui-logging rule "every new LogRecord
   asserted"). (d) `GatewayEdgeUniformNotFoundTest` :390 was loosened from `assertNull(Vary)` to "does not contain the tenant header name";
   assert equality against `Accept` so indistinguishability is pinned. (e) A cookie-mode integration test that observes the revocation request at
   the identity provider (PLAN-26 L2, `variants/03-bff-cookie.adoc` says what is revoked). (f) RUN what #676 merged without running (the Demo Client E2E run on `main` at `52e895a1`, 46719808619, passed after the merge, so this is a
   re-run against this plan's final tree): the Playwright
   suite (`demo-client`, `e2e-demo` profile) including `demo-client/tests/05-cookie-size-budget.spec.js` against the four-slot binding cookies, and
   re-read the cookie-size figures in `doc/user/bff-cookie.adoc` and `doc/development/bff-cookie.adoc` (updated at the eleven-field layout, figures
   not verified by reading); fix what fails and report the run in the landing message.
   - Skills: pm-dev-java:junit-core, pm-dev-java-cui:cui-testing, pm-dev-java:junit-integration, plan-marshall:ref-code-quality
   - Persona: module-tester
7. **Configuration contract and boot-rule hygiene.** (a) The `IssuerConfig.Jwks` Javadoc repeats the three admitted refresh ranges in prose
   (:77, :84, :91) with no guard test: derive them from one source or guard them. (b) The documented restriction of `source: file` has no traced
   coverage in `ConfigModelContractTest`: add or show it. (c) Boot refusal messages echo configured values raw (`default_view`, trusted proxies, the
   base-URL alias, WebSocket origins, anchor prefixes): render each through the same bounded, sanitized form the other refusals use, with a test per
   site. (d) About forty older comment inaccuracies in the BFF files (PLAN-23 audit, hygiene): sweep the files this plan already touches and list
   the rest in the landing message rather than guessing. (e) `oidc.client_authentication.jwks_path` defaults to `/auth/jwks`, outside a build-time
   context path, like `login.default_return_url`'s default (downstream 0.2.4 residual; PLAN-20 added no default, so the new step-up path does not
   inherit it): fix the defaults to follow the context path, or document the limit in `doc/user/context-path.adoc` and refuse nothing.
   - Skills: pm-dev-java:java-core, plan-marshall:ref-code-quality, pm-dev-java:junit-core, pm-dev-java-cui:cui-logging
   - Persona: implementer
8. **Documentation truth-up.** (a) `ADR-0018` :92 ("It judges four keys") and :445 ("The boot does not hold the callback, the logout path …") now
   contradict `ReservedPathRules.validateCallbackAndLogoutPaths` and `validateReservedPathsDistinct` (PLAN-20 L2-3): amend the ADR. (b)
   `doc/configuration/authentication-and-oidc.adoc` :252 and ADR-0080 :140 and :149 still describe the retired discovery behaviour (PLAN-34 L2). (c)
   ADR-0080 and the ADR-0018 amendment do not link ADR-0071; the BFF-09 summary row in `doc/security-threat-model.adoc` omits a failed revocation
   and a session without a refresh token from its not-revoked list; `doc/variants/03-bff-cookie.adoc` :298 drops two conditions the prose carries
   (PLAN-26 L2, not re-read). (d) "foreign issuer" wording in the `TokenRefreshCoordinator` Javadoc and in test names; the PLAN-34 D6-drop reason
   lives only in a pull request body: put it in ADR-0063 or the threat model. (e) ADR-0085's title and Consequences say a source at saturation
   refuses logins from "any other source" and that it "refuses only at saturation", but the own-oldest branch runs before the saturation check
   (`InMemoryPendingAuthorizationStore` :178-185); fix the wording, not the behaviour. (f) `SheriffMetrics` Javadoc :56, :130, :351-358 still says
   `sheriff_session_events_total` counts session lifecycle events; the architecture document says the pending store is its one recorder. (g) "100 ms
   apart": the guard sets `.delay(100, MILLIS)` and no `.jitter(...)`, and SmallRye Fault Tolerance 6.11.1 defaults the jitter to 200 ms; soften
   the wording at ADR-0064 :86, `doc/configuration/routing-and-forwarding.adoc` :566, `UpstreamGuards.java` :85 and :141, and
   `doc/resources/diagrams/downstream-client-planes.svg` :12, or set `.jitter(0, MILLIS)` if a fixed gap is intended (operator choice at outline).
   (h) PLAN-33's L3-6 and L3-7 residue was routed to PLAN-35 deliverable 11 and never re-read: check `SessionBinding.PersistResult` `@since`
   (:360, :367, :375) and the wording lag in `doc/user/bff-session.adoc` :1003 and :870 and `doc/variants/02-bff-session.adoc` :208, and fix what
   remains. Every sibling document is swept in the same act for each wording fix (standing practice).
   - Skills: pm-documents:ref-asciidoc, pm-documents:ref-documentation, pm-documents:ref-narrative-styles
   - Persona: documenter
9. **ADR for the circuit breaker's identity (open since PLAN-30, #448).** `GatewayEdgeRoute.guardFor` no longer registers the breaker under a SmallRye
   name (the JVM-global registry rejected a reused upstream port once the abortive close freed `TIME_WAIT`); the guard, keyed
   `scheme://host:port:h2=…:retry=…`, is the identity. No ADR records it (ADR-0064 does not mention keying or `guardFor`). Write it from the draft
   `.plan/temp/adr-propose-plan-30-breaker-identity-draft.adoc`, which is git-ignored and lives ONLY in the primary checkout (read it by absolute
   path; it is a lead, verify every claim against `main`). Before writing, read (1) whether `SO_LINGER 0` is still at `EgressClients` :221, and (2) the
   result of the sibling epic's `PLAN-V02-46` (FIN-first close instead of the abortive one: if adopted, the `TIME_WAIT` behaviour that forced this
   identity returns and the ADR must say the guard-keyed identity keeps working); that plan's row was not found in `api-sheriff-0-3-0`'s queue, so its
   status is unknown. Stale breaker-name comments and other advisory leftovers are listed in `landings/PLAN-30.md` § Residue. Derive the ADR ordinal at
   write time (0087 at `52e895a1`).
   - Skills: pm-documents:ref-asciidoc, pm-documents:ref-documentation, pm-documents:ref-narrative-styles
   - Persona: documenter
10. **The approved cleanup.** (a) Drop the unused dependency `token-sheriff-client-quarkus` (`api-sheriff/pom.xml` :121; no import of
    `de.cuioss.sheriff.token.client.quarkus` in `api-sheriff/src/main` at `52e895a1`). **The operator approved this dependency change on
    2026-11-27**, which is the approval CLAUDE.md requires; no other dependency is added or changed. Re-measure the BOM comment with it. (b)
    Consolidate the Cookie-header parse loop copied five times into one helper: `SealedSessionCookieCodec` :507, `SessionActivityCookieCodec` :233,
    `RpInitiatedLogout` :365, `BindingCookieCodec` :174 (moved from :101 by PLAN-20), `SessionCookieCodec` :113; `http/GatewayCookies` is the likely
    home, the outline decides. Behaviour is unchanged and each caller's existing tests stay green; add one test on the helper for the edge set
    (empty header, a duplicate name, no `=`, surrounding whitespace, an oversized pair). (c) Deduplicate the CIDR parse (`EdgeRules` :164-173 against
    the copy in `forward/TcpPeerGate`) and the trust-all guard in `EgressTrustProfileResolver` and `JwksTrustProfileResolver` :174 (the last two not
    read in detail).
    - Skills: pm-dev-java:java-core, plan-marshall:ref-code-quality, pm-dev-java:java-cdi
    - Persona: implementer
11. **The per-request access log (design DECIDED 2026-11-27, operator).** OFF by default; ONE documented switch enables Quarkus's HTTP access log with
    a fixed, gateway-owned pattern that carries no query string and no `Authorization`, `Cookie` or `Set-Cookie` value. `origin/main` carries no
    `quarkus.http.access-log.*` setting anywhere, and `sheriff_auth_branch_total` (`SheriffMetrics`) is the only half of PLAN-19's deliverable 5 that
    shipped. Deliver: the configuration key and its boot rule (a concern class, ADR-0071), the fixed pattern, a redaction test that goes RED when a
    sensitive value reaches the log (a request carrying a query string, an `Authorization` header and a `Cookie` header, asserted absent from the
    written line), user and configuration docs, and one ADR (ordinal derived at write time). Whether the chosen auth branch can ride the pattern is an
    outline question (HYPOTHESIS, `quarkus.http.access-log.pattern` and request attributes); if not, the docs say the branch is only the counter.
    - Skills: pm-dev-java:java-core, plan-marshall:ref-code-quality, pm-dev-java:java-quarkus, pm-dev-java:java-security
    - Persona: implementer

## Standing Constraints

- **Pre-1.0:** no `@Deprecated`, no compatibility shim; delete what is unreachable or unused.
- **No dependency is added** without the operator's approval. The one dependency change in this plan is the approved DROP in deliverable 10.
- **A configuration key that parses is not a key that acts.** Every key this plan adds or changes (deliverables 7 and 11) is traced to its reader and a test goes red if the key is deleted.
- **A validator that guards a runtime behaviour reuses the runtime's own normalisation**, never a re-implemented equivalent (standing watch): every boot rule here carries a parity test.
- **Every ADR and WARN number is derived at write time** (`git ls-files doc/adr`, `doc/LogMessages.adoc`), never taken from a number in this spec.
- **A wording fix is swept across every sibling document in the same act**, and prose describing behaviour is verified against the code before it is pushed.
- **Whole-tree `verify -Ppre-commit` rewrites files**; after every run attribute `git status --porcelain` per `doc/development/build-gate-discipline.adoc` and keep only branch-authored hunks. Run the gate and the full verify before every commit that touches build inputs.
- Where the project analyses its pull requests with Sonar (`resolve` reports `sonar: configured`): an open Sonar finding is fixed in a pushed commit, or DISMISSED ONLY ON THE OPERATOR'S SELECTION — the question tool names each finding key, the progress record records the selection as `operator-selected: {issue-key}: {reason}`, and the chosen key is transmitted through `plan-marshall:workflow-integration-sonar:sonar_rest transition --issue-key {key} --transition {falsepositive|wontfix}`. The lane never records a dismissal of its own. The merge gate reads the open-finding count at the head: `0` confirmed, or every remaining finding's key selected by the operator; an `undecidable` read blocks. In-code suppression with a rationale is allowed (`// NOSONAR java:SXXXX <why>`).
- **Do not merge on waived re-fires.** PLAN-20 merged on three operator waivers and a head no bot reviewed; this plan re-validates every head-dependent step at its merge head, and the landing message names any waiver.
- **The landing message carries the typed measurement line** `clean tree` or `dirty tree: N files, of kind K` for the gate run of deliverable 1, and the result of the Playwright run of deliverable 6(f).
- The plan creates and edits NO ledger file (see Write-Boundary).

## Claim Labels

- OBSERVED: `verify -Ppre-commit` left 397 files dirty at a clean `origin/main` (`ea109224`), all `org.openrewrite.java.OrderImports` — read in the archived plan 20's `status.json` § `gate_measurement` and `logs/decision.log` [90dc6b]
  - verdict: contradicted | checked_at: 13ab3cbb | by: kidicap-gateway-requirements/analyze | rescoped: yes | evidence: AuthConfig.java also carried an AutoFormat record de-indent (build-gate-discipline.adoc 45-75); the plan committed it
- OBSERVED: `StepUpResultVerifier` is referenced nowhere in `api-sheriff doc integration-tests` at `52e895a1` — `git grep` re-read 2026-12-01; `PendingAuthorizationRecord.Widening` is built with `session.sub()`, `Attempt.INTERACTIVE`, `Landing.OPENER`, `Purpose.AUTHENTICATION` and no `acr_values` or `max_age` — `StepUpCoordinator` :213-216; the merge sets `.acr(claim(idToken, CLAIM_ACR))` — `CallbackEndpoint` :542
- OBSERVED: the refresh-first leg's S = A premise is stated by the IT's own Javadoc — `BffUpstreamStepUpIT` :129-143; the already-in-A terminal branch — `UpstreamStepUp` :277
- OBSERVED: the replay is GET or HEAD only — `DispatchStage` :340 `BODYLESS_METHODS`
- OBSERVED: three self-resolved LogAsserts — `UpstreamStepUpTest` :280, :313, :333
- OBSERVED: ADR-0018 :92 reads "It judges four keys" and :445 "The boot does not hold the callback, the logout path," — re-read 2026-12-01
- OBSERVED: no `@Disposes` exists in `api-sheriff/src/main`; `api-sheriff/pom.xml` :121 carries `token-sheriff-client-quarkus`; the Cookie parse loop sits at the five sites listed in deliverable 10 — `git grep` 2026-12-01
- OBSERVED: next free ids at `52e895a1` are ADR 0087 and WARN 156 (ADR-0086 and `ApiSheriff-155` are PLAN-20's)
- HYPOTHESIS: the held challenged response leaks when a decision seam throws a non-`GatewayException` — confirm or refute at `TerminalDispatch` :286-308 (verify-at-outline; the leaf read it by reading only)
- HYPOTHESIS: the replay's late-body abort resets the discarded first attempt — confirm or refute at `TerminalDispatch` :304 and `BodylessMethodWatch` (verify-at-outline)
- HYPOTHESIS: a bare RFC 9470 challenge yields `step_up_url` `<path>?` — confirm or refute at `UpstreamStepUp` :388-394 and `StepUpEndpoint` `UpstreamTrigger.isPresent` (verify-at-outline)
- HYPOTHESIS: deliverable 5(b)-(f) and 7(a)-(e) sites and line numbers come from landings read at `3e530b3e` and earlier; every line number is re-read at outline
  - verdict: contradicted | checked_at: 13ab3cbb | by: kidicap-gateway-requirements/analyze | rescoped: no | evidence: 7(a)-(c) partly met at base (TokenValidationRulesJwksRefreshTest DocumentedRange, RefusalEchoEscapingTest 136-210); 7(e) default is /bff/jwks (OidcConfig 601)
- HYPOTHESIS: the PLAN-26 layer-2 remainder (ADR-0071 links, BFF-09 row, `variants/03` :298) is still open — not re-read since 2026-11-30; confirm or refute at the cited documents (verify-at-outline)
  - verdict: contradicted | checked_at: 13ab3cbb | by: kidicap-gateway-requirements/analyze | rescoped: no | evidence: BFF-09 row already lists failed revocation and no refresh token; ADR-0080 still lacks the ADR-0071 link
- HYPOTHESIS: SmallRye Fault Tolerance 6.11.1 defaults the retry jitter to 200 ms — read from bytecode 2026-11-23; the version Quarkus resolves at runtime was not read (verify-at-outline)
- Verify-first clause: every claim above is re-read against `main` at outline; a refuted claim is dropped with its reason in the landing message, never silently. A deliverable whose premise is refuted entirely is reported and not padded.

## Expected Surface

- OBSERVED: `api-sheriff/pom.xml`
- OBSERVED: `api-sheriff/src/main/resources/application.properties`
- OBSERVED: `api-sheriff/src/main/resources/schema/gateway.schema.json`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/BffLogMessages.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/reserved/CallbackEndpoint.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/reserved/StepUpEndpoint.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/refresh/StepUpCoordinator.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/refresh/TokenRefreshCoordinator.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/pending/PendingAuthorizationRecord.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/pending/BindingCookieCodec.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/pending/InMemoryPendingAuthorizationStore.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/challenge/UpstreamStepUp.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/challenge/UpstreamChallenge.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/runtime/BffRuntime.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/runtime/SessionAuthenticationStage.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/logout/BackchannelLogoutReceiver.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/logout/RpInitiatedLogout.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/cookie/SealedSessionCookieCodec.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/cookie/SessionActivityCookieCodec.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/session/SessionCookieCodec.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/http/GatewayCookies.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/GatewayEdgeRoute.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/terminal/TerminalDispatch.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/upstream/DispatchStage.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/upstream/UpstreamGuards.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/edge/error/ErrorResponseWriter.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/pipeline/SecurityHeadersStage.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/auth/TokenValidatorProducer.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/auth/RetryingJwksLoader.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/auth/JwksTrustProfileResolver.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/tls/EgressTrustProfileResolver.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/forward/TcpPeerGate.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/quarkus/BffRuntimeProducer.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/quarkus/GatewayReadinessCheck.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/quarkus/SheriffMetrics.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/ConfigLogMessages.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/model/IssuerConfig.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/EdgeRules.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/ReservedPathRules.java`
- HYPOTHESIS: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/model/` — the access-log key's config record (verify-at-outline)
- HYPOTHESIS: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/` — the access-log boot rule in a new concern class (verify-at-outline)
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/` — directory: the shared validator-closing fixture, the three PLAN-34 gap tests, the weak LogAsserts, the 404 `Vary` test, the new tests of deliverables 2, 3, 5, 7, 10, 11
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/edge/GatewayEdgeUniformNotFoundTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/config/model/ConfigModelContractTest.java`
- OBSERVED: `api-sheriff/src/main/java/` — directory: deliverable 1's whitespace-only pass (175 files of the measurement), only if the outline picks option (b) or the cause is drift
- OBSERVED: `integration-tests/src/test/java/` — directory: the scripted-token-endpoint IT of deliverable 4, the cookie-mode revocation IT of deliverable 6
- OBSERVED: `integration-tests/src/main/docker/`
- OBSERVED: `demo-client/tests/` — directory: the Playwright run of deliverable 6(f)
- OBSERVED: `doc/LogMessages.adoc`
- OBSERVED: `doc/adr/` — directory: ADR-0018, 0063, 0064, 0080, 0085, 0086 amended; the new breaker-identity ADR and the access-log ADR
- OBSERVED: `doc/security-threat-model.adoc`
- OBSERVED: `doc/configuration.adoc`
- OBSERVED: `doc/configuration/authentication-and-oidc.adoc`
- OBSERVED: `doc/configuration/routing-and-forwarding.adoc`
- OBSERVED: `doc/architecture/authentication-and-bff.adoc`
- OBSERVED: `doc/user/bff-session.adoc`
- OBSERVED: `doc/user/bff-cookie.adoc`
- OBSERVED: `doc/user/context-path.adoc`
- OBSERVED: `doc/development/bff-cookie.adoc`
- OBSERVED: `doc/variants/02-bff-session.adoc`
- OBSERVED: `doc/variants/03-bff-cookie.adoc`
- OBSERVED: `doc/resources/diagrams/downstream-client-planes.svg`

## Dependencies and Sequencing

- Depends on: PLAN-20 (landed, #676, `52e895a1`).
- Overlaps with: none live. Every other plan of the epic is shipped or superseded; the sibling epic `api-sheriff-0-3-0` is in its close-out and shares no staged plan on these files.
- Adjacent to: PLAN-20's `UpstreamStepUp` and `StepUpEndpoint` (deliverables 2, 3 and 4 amend them; read ADR-0086 first); ADR-0057 rejects merging the gateway-declared and the upstream-signalled legs, so the two stay separate mechanisms.
- Sequencing inside the plan: deliverable 1 first; deliverables 2, 3, 4 touch the same step-up files and run in that order; deliverable 8 runs last so the documents describe what landed.
- Pairing: this is the epic's last plan; nothing is paired with it.

## Hand-Off Command

```text
/plan-marshall task="implement .plan/orchestrator/kidicap-gateway-requirements/plans/PLAN-36-closing-fix-and-cleanup-pass.md"
```

## Write-Boundary

The plan implementing this spec touches only its own repository source and tests. It creates
and edits NO file under `.plan/orchestrator/` other than its own
`inbox/{sender}-{seq}` message — the orchestrator owns every other ledger write — and reports
its outcome through its PR and its inbox message. The inbox exception's qualifiers and the
sole sanctioned write mechanism are stated in
`persona-plan-orchestrator/standards/orchestration-model.md` § Ledger Write-Boundary.
