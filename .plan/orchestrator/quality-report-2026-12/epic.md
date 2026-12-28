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

- PLAN-01 — 34 findings (8 HIGH, 8 MEDIUM, 14 LOW, 4 INFO), 4 deliverables.
- PLAN-02 — 15 findings (1 HIGH, 7 MEDIUM, 6 LOW, 1 INFO), 3 deliverables.
- PLAN-03 — 38 findings (3 HIGH, 9 MEDIUM, 23 LOW, 3 INFO), 4 deliverables.
- PLAN-04 — 16 findings (1 HIGH, 2 MEDIUM, 10 LOW, 3 INFO), 3 deliverables.
- PLAN-05 — 13 findings (3 MEDIUM, 6 LOW, 4 INFO), 3 deliverables. Gateway-owned session findings only; the other 15 moved to `api-sheriff-tokensheriff-dedup` PLAN-05.
- PLAN-06 — 17 findings (1 HIGH, 5 MEDIUM, 9 LOW, 2 INFO), 4 deliverables.
- PLAN-07 — 45 findings (3 MEDIUM, 33 LOW, 9 INFO), 4 deliverables.
- PLAN-08 — 43 findings (3 MEDIUM, 33 LOW, 7 INFO), 5 deliverables. Prefer after PLAN-01..06.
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

## Open Defects

- Inbox message `rb-10-cui-http-3-4-upgrade-001.md` (PLAN-10) is incomplete: `total_tokens=unknown`. The harness
  measured none, so the figure cannot be recovered. Every other required fact is present.

## Watches

- `SniFrontListenerTest.aBudgetAtTheCapLetsADarkTargetTakeTheWholeCap` timed out once (30 s) on Java 27 in the Maven
  Build run 52209502272 of `89ab86e5` on `main` and passed on the rerun. PLAN-10 did not touch that code. PLAN-04 owns
  `SniFrontListener`; a second occurrence makes it a deliverable there.
