# Epic: Fix the findings of the 2026-12 quality report

slug: quality-report-2026-12

> Hand-written narrative for one epic under `.plan/orchestrator/quality-report-2026-12/`. The ledger JSON files and
> `resume_anchor.md` are the machine authority; START HERE and the Ordered Queue live in the generated
> `queue-view.md` next to this file, which is never hand-edited.

## Vision

The full code, test, documentation and security review at `1547a67d` (reports archived in this epic under
`archive/quality-report/`; first published under `doc/quality-report/` by PR #735, `f77c0834`) recorded 250 findings, none refuted by the adversarial verification:
20 HIGH, 48 MEDIUM, 148 LOW, 34 INFO. This epic fixes them in API Sheriff. It is too large for one plan, so it
is cut by code area into ten plans, each fixing every finding of its area in one pull request through
`/land-spec`. Done means every finding id is fixed, shown not reproducible, or handed to a named owner, and
the threat model states only what a test proves.

Source of every finding: `archive/quality-report/findings.adoc` § `QR-NNN` in this epic's tree. Nothing is in production and the
project is pre-1.0, so breaking changes are free.

## Queue annotations

- PLAN-01 — shipped as #761 (`d55b4f9d`); residue is deliverable 4 of PLAN-02; record `landings/PLAN-01.md` (history.md:37-37).
- PLAN-02 — shipped as #764 (`caa0afa0`) and #769 (`b07134ba`); residue is deliverable 4 of PLAN-09; record `landings/PLAN-02.md`.
- PLAN-03 — 38 findings (3 HIGH, 9 MEDIUM, 23 LOW, 3 INFO), 4 deliverables, plus deliverable 5 (QR-046, publish wiring) and deliverable 6 (the boot rules of QR-061 and the statements the PLAN-08 landing left untrue). Six deliverables is the cap; nothing more is appended.
- PLAN-04 — 16 findings (1 HIGH, 2 MEDIUM, 10 LOW, 3 INFO), 3 deliverables.
- PLAN-05 — shipped as #760 (`3167dab4`); QR-164 remainder is deliverable 6 of PLAN-08; record `landings/PLAN-05.md` (history.md:41-41).
- PLAN-06 — shipped as #763 (`3c7a194d`); four untrue statements are deliverable 5 of PLAN-07; record `landings/PLAN-06.md`.
- PLAN-07 — 45 findings (3 MEDIUM, 33 LOW, 9 INFO), 4 deliverables, plus deliverable 5: the statements the PLAN-06 landing left untrue (GW-10 test attribution, the comment on the switched-off binder, QR-213 and QR-210 remainders). Deliverable 5 edits one comment in `application.properties`; the plan changes no production behaviour.
- PLAN-08 — shipped as #767 (`810d1444`) and #768 (`84e18646`); residue is deliverable 4 of PLAN-09 and deliverable 6 of PLAN-03; record `landings/PLAN-08.md`.
- PLAN-09 — 8 findings (3 HIGH, 3 MEDIUM, 2 LOW) plus the asset-route gap found in the landing of PLAN-10, 3 deliverables, plus deliverable 4: the residue of the PLAN-02 and PLAN-08 landings (cache-targeted fields beside a gateway cookie, a repeated header a route matches on, one diagram text) and deliverable 5 (QR-043). PLAN-01, PLAN-02 and PLAN-10 have landed, so nothing blocks it.
- PLAN-10 — shipped as #758 (`89ab86e5`); record `landings/PLAN-10.md` (history.md:46-46).
- Not in this epic: QR-022, QR-023, QR-040 (token validation) were sent to the epic
  `api-sheriff-tokensheriff-dedup` as an inbox finding on 2026-12-25. The library-side changes behind
  PLAN-09 are the cui-http epic `cui-http-3-4-gateway-contract` in the cui-http repository.

## Decisions

- 2026-12-25 — One epic for all API Sheriff findings, cut into large plans by code area (operator: "make it
  one orchestrator. It should be large plans to fix many findings per one go"). Alternative: one plan per
  HIGH finding plus residue plans; rejected by the operator.
- 2026-12-25 — Plan profile `consolidating`, parallelization scope 2 (operator answers).
- 2026-12-25 — Lane `runbook` for every row; the hand-off is `/land-spec <spec>` (operator: "We use land-spec
  with fable for that").
- 2026-12-25 — Split guard: no plan exceeds five deliverables; the size is in findings per deliverable
  (up to 24), accepted on the operator's large-plan instruction. Each spec carries a 150-changed-files stop
  rule so an oversized pull request ends with a named remainder.
- 2026-12-25 — Findings are assigned by the review slice that found them (code area), with these moves: the
  eleven path-decoding, header-fold and forwarded findings to PLAN-09; QR-065 to PLAN-02; QR-027 to PLAN-06;
  QR-132 and QR-221 to PLAN-08; QR-059 (a missing unit test) to PLAN-07; WIRE-ADR findings located under `doc/adr/` to PLAN-08.
- 2026-12-25 — PLAN-09 staged as `parked`: its premise (the cui-http 3.4 API) does not exist yet.
- 2026-12-25 — Token findings QR-022, QR-023, QR-040 go to `api-sheriff-tokensheriff-dedup` (operator: "Token
  findings: yes").
- 2026-12-25 — The review reports live in this epic's tree under `archive/quality-report/` and are removed
  from `doc/quality-report/` (operator: "When there is an orchestrator, the quality-report documents should
  be moved into it (archive section)"). They are the epic's source material, not product documentation;
  every spec cites the archived path.
- 2026-12-25 — PLAN-05 re-cut against Token Sheriff's epic `client-framework-aspects` (operator): fifteen of
  its 28 findings sit in gateway code that Token Sheriff 0.9.11 replaces (QR-014, QR-016, QR-042, QR-057,
  QR-062, QR-082, QR-102, QR-109, QR-121, QR-159, QR-161, QR-165, QR-191, QR-192, QR-243). They moved to
  `api-sheriff-tokensheriff-dedup` PLAN-05 as acceptance checks of the session-module adoption. This epic now
  carries 232 findings in its own plans.
- 2026-12-27 — PLAN-10 staged as the first plan (operator: "Stage a new first plan to analyz and fix ... adapt the
  configuration / documentation of it as well reflecting the new behavior. Adapt the other plains on the
  correspodning topoic as well"). It carries the parent update of the blocked pull request #757 and the findings the
  new library rule settles: QR-003, QR-188 and QR-194 moved from PLAN-09. The request to fix #757 is recorded in the
  spec as the operator's approval of `cui-quarkus-parent` 2.3.1.
- 2026-12-27 — Operator decision: `lenient` admits a `;` or `%3B` in a path, as in cui-http, and the effects and
  consequences are documented ("lenient should allow this, like in cui-http"). QR-003 is thereby closed under
  `strict`, `paranoid` and `minimal` and an accepted, documented risk under `lenient`. Rejected: refuse it under every
  profile (the orchestrator's first draft of PLAN-10); add a key.
- 2026-12-27 — Orchestrator decision following from it: paths a client will request (redirect targets, portal entries,
  return URLs, a rewritten `Location`) follow the gateway-wide profile; the reserved paths and `portal.path` refuse a
  `;` under every profile.
- 2026-12-27 — PLAN-10 ships the version change on its own branch and closes #757 as superseded, because the fix
  needs changes the update bot's branch does not carry.
- 2026-12-27 — PLAN-01 to PLAN-09 depend on PLAN-10. Alternative: run PLAN-01 beside it; not taken, because PLAN-01
  shares `GatewayEdgeRouteTest`, the hardening pages and the threat model with it and would build on the old library.
- 2026-12-28 — PLAN-10 landing: the asset-route gap (`lenient` refuses a `;` there, the documentation says it admits
  it) goes into PLAN-09 deliverable 2, which rewrites the same class. The minor and info findings stay in
  `landings/PLAN-10.md`, as the plan profile `consolidating` asks.
- 2026-12-29 — PLAN-01 and PLAN-05 landings reconciled. Each was read by a read-only agent on three layers and the
  serious points re-read by the orchestrator. Under the profile `consolidating` the blocker candidate, the two majors
  and the false claims of PLAN-01 became deliverable 4 of PLAN-02 (same workstream, next in the queue), and the false
  claims of PLAN-05 deliverable 6 of PLAN-08 (they are stale statements in documents and Javadoc). Alternative for
  the WebSocket points: a plan of their own ahead of PLAN-02; not taken without the operator's word, and offered to
  the operator. Minors and infos stay in the landing records.
- 2026-12-29 — The WebSocket points (L3-1, L3-2 of `landings/PLAN-01.md`) rest on a reading of the code and of the
  Vert.x bytecode, not on a run. Deliverable 4 of PLAN-02 therefore asks for a test that shows each before the fix.
- 2026-12-29 — PLAN-06 landing reconciled (#763, `3c7a194d`), read by a read-only agent on three layers, the points
  re-read by the orchestrator as listed in `landings/PLAN-06.md`. No blocker and no major. Under the profile
  `consolidating` the four untrue statements became deliverable 5 of PLAN-07 (it owns the test corpus, the
  integration-test compose file and the topology page; PLAN-08 is at the cap). Minors, infos and the lane's one
  misstatement stay in the landing record.
- 2026-12-29 — The operator answered the alternative offered in the entry of 2026-12-29 above: the WebSocket points
  stay in PLAN-02 deliverable 4 and get no plan of their own (answer of 2026-12-29, decision log `624d48`).
  [decided 2026-12-29, handle-open, orchestrator: the question is answered and recorded here]
- 2026-12-29 — handle-open, decided by the orchestrator (threshold 90, from the knob). (1) The WebSocket defect and
  (2) QR-043 stay open with PLAN-02 deliverable 4: the spec names both (`plans/PLAN-02-routing-assets-forwarding.md:44`),
  the row is `running`, and the operator ruled out a plan of their own; confidence 95 each. They are retired by the
  landing of PLAN-02, not here. (3) The `SniFrontListenerTest` watch stays armed: the five Maven Build runs on `main`
  after `89ab86e5` (`1f97badf`, `3167dab4`, `d55b4f9d`, `09c637f8`, `3c7a194d`) each passed on the first attempt;
  pull-request runs were not searched; confidence 93. Follow-up: a second timeout makes it a deliverable of PLAN-04.
  The other six open items were put to the operator.
- 2026-12-29 — handle-open answers of the operator. Item 1, the `final_redirect` echo in the boot error
  (`config/validation/rule/OidcClientRules.java:525`): proposal 2, it stays in `landings/PLAN-05.md` only. Not taken:
  append to PLAN-03 as deliverable 5 (the orchestrator's recommendation, confidence 85), an ad-hoc pull request.
  No follow-up.
  Item 2, the gate churn: proposal 2, appended to PLAN-07 as deliverable 6 (measure the dirty set, find how the drift
  re-entered, one whitespace-only commit that can be split off, record in `build-gate-discipline.adoc`). Not taken:
  a formatter pass as its own pull request now (the orchestrator's recommendation, confidence 70), leave as a watch.
  Consequences: PLAN-07 is at the cap of six deliverables, and its surface now declares the source trees of three
  modules, so it overlaps every plan that touches Java sources. Follow-up: PLAN-07 deliverable 6.
  Item 3, memory-killed parallel builds: proposal 1, the build-slot cap of the machine goes from 2 to 1
  (`max_slots`, machine configuration of the build server). Not taken: `--no-parallel` per gate build in the
  runbook, one plan at a time, leave as a watch. The orchestrator recommended it at confidence 75 and did not
  measure the memory of the machine. Follow-up: the operator sets the cap (a machine setting, changed by no plan and
  not by the orchestrator); the watch stays until a pair of plans has run without a kill.
  Done by the operator on 2026-12-29: `manage_build_server config set --max-slots 1` answered `max_slots: 1`,
  source `machine_config`; a running daemon applies it on its next submit.
  Item 4, QR-046 publish wiring: proposal 1 (the orchestrator's recommendation, confidence 60), appended to
  PLAN-03 as deliverable 5: publishing becomes opt-in for a project that inherits the build parent, after a build
  confirms that the parent still publishes itself; if that is refuted, no wiring changes and the warning stays. Not
  taken: accept the warning as final, raise it at `cui-parent-pom`. The operator's approval covers that default of
  the build parent only: no release, no deploy and no release version. PLAN-03 now has 5 deliverables and three more
  surface entries (`build-parent/pom.xml`, `doc/user/downstream-parent.adoc`, `BuildParentContractTest.java`).
  Follow-up: PLAN-03 deliverable 5.
  Item 5, QR-248 remainder: proposal 2 (the orchestrator's recommendation, confidence 65). A concurrency group
  for `release.yml` and a narrower `allowed_tools` in `claude.yml:82` go into one small ad-hoc pull request outside
  the epic; `egress-policy: audit` (`release.yml:241,904,1449`) stays until an allow-list is measured from the audit
  log of a real release; `.github/project.yml` stays untouched (a change starts the Release workflow). Not taken:
  accept all four, a plan of the epic (PLAN-07 is at the cap). Follow-up: the operator starts the ad-hoc pull request;
  the orchestrator edits no workflow. The entry stays open until that pull request is merged.
  Item 6, final heads merged without a review of that head: proposal 1 (the orchestrator's recommendation,
  confidence 70). It stays as it is; the three-layer reading of every merged change in `analyze` is the control.
  Not taken: require the review of the final head in every staged spec, a reviewing agent before the enqueue by a
  runbook line. Accepted cost: a defect of a last push reaches `main` before it is found. No follow-up; the watch is
  settled and the next cleanup may relocate it.
- 2027-01-01 — PLAN-02 and PLAN-08 landings reconciled. Each was read by a read-only agent on three layers and the
  points re-read by the orchestrator as listed in the two records. No blocker. One major, which predates both plans:
  a relayed response with a gateway cookie keeps the upstream's cache-targeted fields (`landings/PLAN-08.md` L3-1).
  Under the profile `consolidating` the major, the header mismatch of `landings/PLAN-02.md` L3-1 and the diagram text
  became deliverable 4 of PLAN-09 (same request and asset classes); the untrue statements on `ApiSheriff-200` and on
  readiness, with the validator rules QR-061 recommends, became deliverable 6 of PLAN-03 (the boot rules). Not taken:
  a plan of its own for the major, because PLAN-09 is unblocked and next in its workstream.
- 2027-01-01 — QR-021 counts as closed: its recommendation allows stating the disclosure, and ADR-0076, GW-16 and the
  operator page state it. A change of the code would be a new decision of the operator.
- 2027-01-01 — handle-open, decided by the orchestrator (threshold 90, from the knob): the `DispatchStageTest` watch
  stays armed. None of the last ten Maven Build runs on `main` (`3c7a194d` to `748f7a59`) failed in it; the one red run
  (`caa0afa0`) had another cause. Confidence 92. Follow-up: a failure on `main` makes it a deliverable of the plan
  that owns `DispatchStage`. QR-043, QR-021 and the ADR-0002 citation in the epic `api-sheriff-0-3-0` go to the operator.
- 2027-01-01 — handle-open answers of the operator. Item 1, QR-043: proposal 1 (the orchestrator's recommendation,
  confidence 65), appended to PLAN-09 as deliverable 5: an upstream connection is taken out of use for new calls before
  it carries a fixed number of resets, after a run confirms that Vert.x allows it; if that is refuted, no behaviour
  changes and the finding returns to the operator. Not taken: accept the documented residual, leave it open.
  Follow-up: PLAN-09 deliverable 5.
  Item 2, QR-021: proposal 1 (the orchestrator's recommendation, confidence 80). The disclosure of declared host names
  under `block` and `delay` stays documented (ADR-0076, GW-16, `doc/user/edge-security.adoc`), no code change; QR-021 is
  closed. Not taken: judge a source over all hosts (everyone behind a shared address would be blocked on every host),
  leave it open. No follow-up.
  Item 3, the citation of the removed ADR-0002 in the epic `api-sheriff-0-3-0` (remainder of QR-132): proposal 1 (the
  orchestrator's recommendation, confidence 85), sent to that epic's inbox as a finding. Not taken: drop it, leave it
  open. Follow-up: the next inbox drain of `api-sheriff-0-3-0`.

## Open Defects

> ↪ Archived to history.md § "Incomplete landing messages of PLAN-10, PLAN-01 and PLAN-05 (token count)" — the three plans shipped and the token count cannot be recovered
> ↪ Archived to history.md § "WebSocket relay buffering and close (PLAN-01 residue, fixed by PLAN-02)" — fixed by #764 with a test for each point
> ↪ Archived to history.md § "Incomplete landing messages of PLAN-02 and PLAN-08 (token count)" — the two plans shipped and the token count cannot be recovered
- QR-043 is open on `main`: cancelled calls of one caller still put their resets on one HTTP/2 connection
  (`edge/upstream/EgressClients.java:343`). Owner: operator.
  PLAN-02 (#764) documented it in the Javadoc of `EgressClients` (:342-347) and in the threat model (:1625-1628), pinned it by a test and changed no
  behaviour. `landings/PLAN-02.md` L3-3.
  Owner since 2027-01-01: PLAN-09 deliverable 5.
  [decided 2027-01-01, handle-open, operator: deliverable 5 of PLAN-09 — Decisions, 2027-01-01 handle-open answers]
  [decided 2026-12-29, handle-open, orchestrator: stays with PLAN-02 deliverable 4, open until PLAN-02 lands — Decisions, 2026-12-29 handle-open]
- A refused `oidc.logout.final_redirect` is echoed into the boot error with its user information
  (`config/validation/rule/OidcClientRules.java:525`). Minor; no plan owns it. `landings/PLAN-05.md` L3-1.
  [keep: open_item — the defect is on `main` and no plan carries it]
  [decided 2026-12-29, handle-open, operator: stays in the landing record only, no plan and no ad-hoc fix — Decisions, 2026-12-29 handle-open answers]
> ↪ Archived to history.md § "Incomplete landing message of PLAN-06 (token count)" — the plan shipped and the token count cannot be recovered
> ↪ Archived to history.md § "QR-046 publish wiring of the build parent (carried by PLAN-03)" — PLAN-03 deliverable 5 carries it
- QR-248, remainder: no concurrency group for `release.yml`, `egress-policy` still `audit`, the `allowed_tools` of
  `claude.yml`, and `.github/project.yml` unchanged. Deferred by the lane, owner: operator. No plan owns it.
  Since #765 (`e84eb33e`) `claude.yml` sets no `allowed_tools` any more (:82), so that part is settled; the other three
  are unchanged on `748f7a59`.
  [keep: open_item — the concurrency group waits for the operator's ad-hoc pull request]
  [decided 2026-12-29, handle-open, operator: concurrency group and `allowed_tools` by an ad-hoc pull request outside the epic, the other two stay — Decisions, 2026-12-29 handle-open answers]

## Watches

- `SniFrontListenerTest.aBudgetAtTheCapLetsADarkTargetTakeTheWholeCap` timed out once (30 s) on Java 27 in the Maven
  Build run 52209502272 of `89ab86e5` on `main` and passed on the rerun. PLAN-10 did not touch that code. PLAN-04 owns
  `SniFrontListener`; a second occurrence makes it a deliverable there.
  [keep: open_item — the watch is open until PLAN-04 lands or the test times out a second time]
  [decided 2026-12-29, handle-open, orchestrator: stays armed, no second occurrence on `main` — Decisions, 2026-12-29 handle-open]
> ↪ Archived to history.md § "Gate churn of verify -Ppre-commit (carried by PLAN-07)" — PLAN-07 deliverable 6 carries it
- Two heavy builds of two sessions at once ended one quality-gate run by the kernel's memory killer in each of the
  two lanes, and again in the lane of PLAN-06, which then built with `--no-parallel`.
  It happened again in the lane of PLAN-02 (two runs). Parallel plans cost each other build time on this machine.
  [keep: open_item — the machine still runs two lanes at once and the next pair of plans meets the same limit]
  [decided 2026-12-29, handle-open, operator: the build-slot cap of the machine goes to 1; the operator sets it — Decisions, 2026-12-29 handle-open answers]
- `DispatchStageTest$BodyDeadlineBehindASlowConnection.connectionWaitIsNotCountedAgainstTheIdleTimeout` failed twice under
  machine load in the lane of PLAN-02, with different symptoms, and passed in every later run. That plan did not touch it.
  A failure on `main` makes it a deliverable of the plan that owns `DispatchStage`.
  [keep: open_item — seen only under load, and no plan carries it]
  [decided 2027-01-01, handle-open, orchestrator: stays armed, no failure on `main` — Decisions, 2027-01-01 handle-open]
> ↪ Archived to history.md § "Final heads merged without a full review (PLAN-01, PLAN-05, PLAN-06)" — accepted by the operator on 2026-12-29

<!-- condensed: history.md -->
