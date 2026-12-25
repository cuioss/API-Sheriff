# Epic: Fix the findings of the 2026-12 quality report

slug: quality-report-2026-12

> Hand-written narrative for one epic under `.plan/orchestrator/quality-report-2026-12/`. The ledger JSON files and
> `resume_anchor.md` are the machine authority; START HERE and the Ordered Queue live in the generated
> `queue-view.md` next to this file, which is never hand-edited.

## Vision

The full code, test, documentation and security review at `1547a67d` (reports archived in this epic under
`archive/quality-report/`; first published under `doc/quality-report/` by PR #735, `f77c0834`) recorded 250 findings, none refuted by the adversarial verification:
20 HIGH, 48 MEDIUM, 148 LOW, 34 INFO. This epic fixes them in API Sheriff. It is too large for one plan, so it
is cut by code area into nine large plans, each fixing every finding of its area in one pull request through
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
- PLAN-09 — 11 findings (4 HIGH, 3 MEDIUM, 4 LOW), 3 deliverables. PARKED: needs cui-http 3.4 on Maven Central (cui-http epic `cui-http-3-4-gateway-contract`) and the operator's approval of the version change; un-park with `queue --transition PLAN-09 --status staged` after re-grounding the spec against the released API.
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

## Open Defects

- none

## Watches

- cui-http 3.4 release — re-check when the cui-http epic `cui-http-3-4-gateway-contract` reports its two
  plans landed and the release cut; then re-ground and un-park PLAN-09.
