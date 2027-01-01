# History: quality-report-2026-12

> Append-only. Settled narrative relocated out of `epic.md`, and the snapshots `condense` takes.

## Incomplete landing messages of PLAN-10, PLAN-01 and PLAN-05 (token count)

Relocated verbatim from `epic.md § Open Defects` on 2026-12-29 by `cleanup`.

- Inbox message `rb-10-cui-http-3-4-upgrade-001.md` (PLAN-10) is incomplete: `total_tokens=unknown`. The harness
  measured none, so the figure cannot be recovered. Every other required fact is present.
- Inbox messages `rb-01-edge-relay-upstream-availability-001.md` (PLAN-01) and `rb-05-bff-session-flow-001.md`
  (PLAN-05) are incomplete in the same way: `total_tokens=unknown`, not recoverable.

<!-- condense-generation: 1 -->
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

- PLAN-01 — SHIPPED 2026-12-29 as #761 (`d55b4f9d`). 30 of 34 findings fixed; QR-018 not reproducible; QR-043 not fixed, QR-108 and QR-233 in part. The reading of the merged code found a blocker candidate and a major in the WebSocket backpressure. All of it is deliverable 4 of PLAN-02. Record: `landings/PLAN-01.md`.
- PLAN-02 — 15 findings (1 HIGH, 7 MEDIUM, 6 LOW, 1 INFO), 3 deliverables, plus deliverable 4: the residue of the PLAN-01 landing (WebSocket backpressure, QR-043, QR-108, QR-233).
- PLAN-03 — 38 findings (3 HIGH, 9 MEDIUM, 23 LOW, 3 INFO), 4 deliverables.
- PLAN-04 — 16 findings (1 HIGH, 2 MEDIUM, 10 LOW, 3 INFO), 3 deliverables.
- PLAN-05 — SHIPPED 2026-12-28 as #760 (`3167dab4`). 12 of 13 findings fixed; QR-164 in part, its remainder is deliverable 6 of PLAN-08. Gateway-owned session findings only; the other 15 moved to `api-sheriff-tokensheriff-dedup` PLAN-05. Record: `landings/PLAN-05.md`.
- PLAN-06 — 17 findings (1 HIGH, 5 MEDIUM, 9 LOW, 2 INFO), 4 deliverables.
- PLAN-07 — 45 findings (3 MEDIUM, 33 LOW, 9 INFO), 4 deliverables.
- PLAN-08 — 43 findings (3 MEDIUM, 33 LOW, 7 INFO), 5 deliverables, plus deliverable 6: the statements the PLAN-05 landing left stale (QR-164 remainder, ADR-0018, ADR-0073, `doc/development/README.adoc`). Six deliverables is the split guard's limit; nothing more is appended. Prefer after PLAN-01..06.
- PLAN-09 — 8 findings (3 HIGH, 3 MEDIUM, 2 LOW) plus the asset-route gap found in the landing of PLAN-10, 3 deliverables. Runs after PLAN-01 and PLAN-02.
- PLAN-10 — SHIPPED 2026-12-28 as #758 (`89ab86e5`). QR-003 closed under `strict`, `paranoid` and `minimal` and an accepted, documented risk under `lenient`; QR-188 and QR-194 fixed. Record: `landings/PLAN-10.md`.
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

## Open Defects

> ↪ Archived to history.md § "Incomplete landing messages of PLAN-10, PLAN-01 and PLAN-05 (token count)" — the three plans shipped and the token count cannot be recovered
- `main` at `d55b4f9d` may let a WebSocket relay buffer without bound after a second hold and resume cycle
  (`edge/relay/WebSocketRelayStage.java:878-893`), and a held-back relay may not finish its close (`:963-968`).
  Found by reading, not confirmed by a run. Owner: PLAN-02 deliverable 4. `landings/PLAN-01.md` L3-1, L3-2.
- QR-043 is open on `main`: cancelled calls of one caller still put their resets on one HTTP/2 connection
  (`edge/upstream/EgressClients.java:343`). Owner: PLAN-02 deliverable 4.
- A refused `oidc.logout.final_redirect` is echoed into the boot error with its user information
  (`config/validation/rule/OidcClientRules.java:525`). Minor; no plan owns it. `landings/PLAN-05.md` L3-1.
  [keep: open_item — the defect is on `main` and no plan carries it]

## Watches

- `SniFrontListenerTest.aBudgetAtTheCapLetsADarkTargetTakeTheWholeCap` timed out once (30 s) on Java 27 in the Maven
  Build run 52209502272 of `89ab86e5` on `main` and passed on the rerun. PLAN-10 did not touch that code. PLAN-04 owns
  `SniFrontListener`; a second occurrence makes it a deliverable there.
  [keep: open_item — the watch is open until PLAN-04 lands or the test times out a second time]
- `verify -Ppre-commit` rewrites blank lines in 450 to 480 files no branch touches, on every run (reported by the
  lanes of PLAN-01 and PLAN-05). Every lane reverts it by hand. PLAN-07 (build and CI) is the plan of that surface;
  not a deliverable yet.
- Two heavy builds of two sessions at once ended one quality-gate run by the kernel's memory killer in each of the
  two lanes. Parallel plans cost each other build time on this machine.
- Neither final head (`de273cfc` of #761, `e238ca2e` of #760) was seen by a full review; the review rate limit of
  one per hour for the account makes a last review of two parallel pull requests expensive.
<!-- end-condense-generation: 1 -->

## Incomplete landing message of PLAN-06 (token count)

- The landing message `rb-06-management-plane-and-build-wiring-001.md` is incomplete: `missing_keys: total_tokens`
  (`unknown`; the harness measured none). Every other required fact was carried. PLAN-06.

## WebSocket relay buffering and close (PLAN-01 residue, fixed by PLAN-02)

- `main` at `d55b4f9d` may let a WebSocket relay buffer without bound after a second hold and resume cycle
  (`edge/relay/WebSocketRelayStage.java:878-893`), and a held-back relay may not finish its close (`:963-968`).
  Found by reading, not confirmed by a run. Owner: PLAN-02 deliverable 4. `landings/PLAN-01.md` L3-1, L3-2.
  [decided 2026-12-29, handle-open, orchestrator: stays with PLAN-02 deliverable 4, open until PLAN-02 lands — Decisions, 2026-12-29 handle-open]

## Final heads merged without a full review (PLAN-01, PLAN-05, PLAN-06)

- Neither final head (`de273cfc` of #761, `e238ca2e` of #760) was seen by a full review, and `29ed5c3a` of #763 (two
  test classes) has no written review; the review rate limit of
  one per hour for the account makes a last review of two parallel pull requests expensive.
  [decided 2026-12-29, handle-open, operator: accepted, the post-merge reading of analyze is the control; the watch is settled — Decisions, 2026-12-29 handle-open answers]

## Incomplete landing messages of PLAN-02 and PLAN-08 (token count)

- The landing messages `rb-02-routing-assets-forwarding-001.md` and `rb-08-documentation-threat-model-adr-001.md` are
  incomplete: `missing_keys: total_tokens` (`unknown`; the harness measured none). Every other required fact was
  carried. PLAN-02, PLAN-08.

## QR-046 publish wiring of the build parent (carried by PLAN-03)

- QR-046, publish wiring: a project that inherits `api-sheriff-build-parent` and runs `deploy` still publishes to
  Maven Central; PLAN-06 added a warning and a contract test only (`build-parent/pom.xml:135-149`,
  `doc/user/downstream-parent.adoc`). Deferred by the lane, owner: operator (a release setting). No plan owns it.
  Owner since 2026-12-29: PLAN-03 deliverable 5.
  [decided 2026-12-29, handle-open, operator: deliverable 5 of PLAN-03, publishing opt-in for inheritors — Decisions, 2026-12-29 handle-open answers]

## Gate churn of verify -Ppre-commit (carried by PLAN-07)

- `verify -Ppre-commit` rewrites blank lines in 450 to 480 files no branch touches, on every run (reported by the
  lanes of PLAN-01 and PLAN-05; the lane of PLAN-06 reports about 138 files,
  the lane of PLAN-08 138 and the lane of PLAN-02 169 per run; 433 of 750 Java files on `748f7a59` carry the double
  blank line between imports). Every lane reverts it by hand. PLAN-07 (build and CI) is the plan of that surface;
  Owner since 2026-12-29: PLAN-07 deliverable 6.
  [decided 2026-12-29, handle-open, operator: deliverable 6 of PLAN-07 — Decisions, 2026-12-29 handle-open answers]
