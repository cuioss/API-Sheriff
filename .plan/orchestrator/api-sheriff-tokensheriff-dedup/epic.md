# Epic: Retire API Sheriff's remaining Token Sheriff duplicates

slug: api-sheriff-tokensheriff-dedup

> Hand-written narrative for one epic under `.plan/orchestrator/api-sheriff-tokensheriff-dedup/`. The
> layout and authority contract live in the central standard — see
> `persona-plan-orchestrator/standards/orchestration-model.md`. The ledger JSON files
> (`status.json`, the `queue/{PLAN-ID}.json` rows) and `resume_anchor.md` are the machine
> authority; any statement here that conflicts with them is stale prose.
>
> START HERE and the Ordered Queue are not in this file. They live in the generated,
> git-tracked `queue-view.md` next to it (see the Persist / Stop-Resume Contract in that
> standard). `queue-view.md` is never hand-edited. A merge conflict in it is never merged by
> hand: merge the source files, run
> `python3 .plan/execute-script.py plan-marshall:plan-orchestrator:orchestrator regenerate-view --slug api-sheriff-tokensheriff-dedup`
> on the merged tree, and `git add` the result.

## Vision

PR #663 (PLAN-34, token-sheriff 0.9.10) deleted most gateway copies of library functionality and kept a
few on purpose. A reuse analysis on 2026-12-06 (API Sheriff `main` `4c7507cb`, Token Sheriff `main`
`6faf79a5`) re-examined every kept copy and found two kinds:

- **Copies the gateway can drop now.** The back-channel logout-token validator and replay guard
  (~475 lines), where the library is stricter and spec-correct (operator decision 2026-12-06: adopt it),
  plus small gateway-internal duplication.
- **Copies that need a library change first.** `RetryingJwksLoader` (~1,040 lines) and the readiness
  key-set view, the `WWW-Authenticate` challenge lexer, the PEM key-pair parser and P-256 check, and the
  log escaper. The library side is staged in Token Sheriff's epic `client-framework-aspects` as PLAN-17
  (JWKS), PLAN-18 (challenge parser, key material) and PLAN-19 (sanitiser), workstream WS-06
  (`TokenSheriff/.plan/orchestrator/client-framework-aspects/`), and ships with Token Sheriff 0.9.11. They
  were staged first in the epic `consumer-seams-0-9-11` (PLAN-01..03), which Token Sheriff merged into
  `client-framework-aspects` and closed on 2026-12-07.

**Done** means: WS-01 shipped; Token Sheriff 0.9.11 released; WS-02 shipped against it; every copy named
in the specs deleted or recorded as deliberately kept with the reason. What stays gateway-owned by design
(session/cookie/CSRF/pending stores, `TokenRefreshCoordinator`, TLS trust profiles, the data plane) is out
of scope — the analysis judged that split sound.

## Queue annotations

- PLAN-01, PLAN-02 (WS-01) — need no library release; may run concurrently (disjoint surfaces).
- PLAN-03, PLAN-04 (WS-02) — PARKED until Token Sheriff 0.9.11 is on Maven Central. Unpark with
  `queue --transition PLAN-03 --status staged` once the release exists, after re-grounding both specs
  against the released API (`cleanup`). PLAN-03 owns the version bump; PLAN-04 depends on it.
- PLAN-05 — parked: needs Token Sheriff 0.9.11 and PLAN-03; adding the `token-sheriff-session` artifact needs the
  operator's approval. Runs after PLAN-01, PLAN-02 and PLAN-04, and after PLAN-05 of `quality-report-2026-12`.

## Decisions

- 2026-12-06 — Operator: adopt Token Sheriff's `LogoutTokenValidator` unchanged, accepting its stricter
  checks (spec-object `events` only, padded `typ`, blank `sub` beside `sid`, non-string `jti`, blank
  `nonce`). Rationale: spec-correct, and the gateway's leniency only existed because it read stringified
  claims. Staged as PLAN-01.
- 2026-12-06 — Two workstreams split by the release gate: WS-01 now, WS-02 after 0.9.11. WS-02 rows are
  staged as `parked`, the ledger's "paused, resumes onto its declared surface" status, rather than
  expressing a cross-repository dependency the dependency reader cannot resolve.
- 2026-12-06 — Not staged here: the step-up helpers (stored-`acr` verifier, PAR-pushed step-up) and the
  refresh/logout helpers. Token Sheriff routed them to its `client-framework-aspects` epic, whose release is
  not dated; see Watches. The gateway's `sessionSatisfiesChallenge` stays until that seam ships.
- 2026-12-06 — `parallelization_scope` 2 (operator). Plan-profile default (executor lacks `profile`).
- 2026-12-07 — Repointed (operator, from the Token Sheriff session): Token Sheriff merged its epic
  `consumer-seams-0-9-11` into `client-framework-aspects`, so one orchestrator carries release 0.9.11. The
  library plans keep their substance under new ids: its PLAN-01 is now `client-framework-aspects` PLAN-17,
  PLAN-02 is PLAN-18, PLAN-03 is PLAN-19. Every pointer in this ledger now names the new ids. Token Sheriff
  scoped 0.9.11 as its PLAN-14, -16, -17, -18, -19, -02 and -11; its PLAN-02 carries the stored-session
  step-up verifier and PAR-pushed step-up, so that part of the Watch below arrives with 0.9.11.
- 2026-12-25 — Operator: the 2026-12 quality review's session findings in code that Token Sheriff 0.9.11
  replaces are not fixed in the gateway copies. They moved here from the epic `quality-report-2026-12`
  (15 findings, QR-014 and QR-016 HIGH) as the acceptance checks of the new PLAN-05, which moves the BFF
  session layer onto `token-sheriff-session` and the client seams. PLAN-05 is parked behind PLAN-03 and
  Token Sheriff 0.9.11, lane `runbook` (`/land-spec`). Accepted cost: QR-014 and QR-016 stay open until then;
  nothing is in production. Seven deliverables' worth of scope is held in six; proceeding unsplit because the
  session core, refresh and user-info share one record type and cannot land separately.

## Open Defects

- Tooling (plan-marshall): `orchestrator corpus spec-skills` may fail with `No module named
  'extension_base'` (observed in the Token Sheriff executor the same day); `Skills:` lines were filled by
  hand from the installed skill list — source: decompose 2026-12-06.

## Watches

- Token Sheriff `client-framework-aspects` PLAN-17 to PLAN-19 progress and the 0.9.11 release — trigger to
  unpark WS-02.
- Token Sheriff `client-framework-aspects` inbox messages `consumer-seams-0-9-11-001..003` (step-up
  verifier for a stored session, PAR-pushed step-up, refresh/logout helpers), drained there on 2026-12-07:
  the step-up items went into its PLAN-02 (in release 0.9.11), the refresh/logout helpers into its PLAN-04
  (a later release, after its ADR-0033). When a release carries them,
  stage a follow-up here to delete `BffRuntimeProducer.sessionSatisfiesChallenge`, the PAR sequence in
  `ScopedEngineFlows.stepUp`/`pushedRedirect`, and the small helpers in `TokenRefreshCoordinator` and
  `RpInitiatedLogout`.
- PLAN-35 follow-up "`RetryingJwksLoader` publication leak (~786-801)" is retired by PLAN-03's deletion,
  not fixed separately.
