# Settled narrative — kidicap-gateway-requirements

Relocated from `epic.md` by the `cleanup` verb on 2026-09-21, operator-confirmed. Every item's subject is
CLOSED. Content is verbatim; `epic.md` carries a pointer at each origin. Nothing here is re-derived — a
retraction and a resolved defect are the anti-rework record.

## PLAN-15 abandonment retraction

- ~~PLAN-15 has no plan directory and may be abandoned~~ — **RETRACTED 2026-09-17, do not re-derive.**
  The orchestrator looked only at the main checkout's `.plan/local/plans/`; PLAN-15 is running normally
  and its plan state lives in its own worktree at
  `.plan/local/worktrees/routing-and-response-headers/.plan/local/plans/routing-and-response-headers`
  (operator-confirmed). A plan's absence from the main checkout's plan directory is NOT evidence of an
  abandoned plan while its worktree exists.
- RESOLVED 2026-09-18 — PLAN-15's seven PR-body follow-ups are filed as cuioss/API-Sheriff issues:
  #323 `sameOrigin` encoded-spelling blind spot (bug), #324 file-level `declaresLimitShapedKey`
  granularity (bug), #325 anchor-coverage rule restated four times (docs), #326 hand-mirrored IT
  `security_headers`/`cors` fixtures, #327 five slash-stripping helpers, #328 no native IT assertion for
  redirect `no-store`, #329 `forward` block on a redirect route accepted but never read (bug). None is
  owned by a plan in this epic; they are repository backlog. — source: landing `landings/PLAN-15.md`

## PLAN-15 follow-ups filed as issues

- RESOLVED 2026-09-18 — PLAN-15's seven PR-body follow-ups are filed as cuioss/API-Sheriff issues:
  #323 `sameOrigin` encoded-spelling blind spot (bug), #324 file-level `declaresLimitShapedKey`
  granularity (bug), #325 anchor-coverage rule restated four times (docs), #326 hand-mirrored IT
  `security_headers`/`cors` fixtures, #327 five slash-stripping helpers, #328 no native IT assertion for
  redirect `no-store`, #329 `forward` block on a redirect route accepted but never read (bug). None is
  owned by a plan in this epic; they are repository backlog. — source: landing `landings/PLAN-15.md`

## PLAN-15 PR chain, retired

- RETIRED 2026-09-17 — PLAN-15's PR chain (#310–#313, #316–#318 closed unmerged over the CI-trigger
  problem cuioss/cuioss-organization#279) ended with PR #320 merging as 93a4b3e; corroborated on
  `origin/main`. The reviewed work reached `main`. Residue moved to Open Defects.

## cui-http #236 and the 3.1 release, resolved

- RESOLVED 2026-09-17: cuioss/cui-http#236 closed by PR #239; cui-http `3.1` released 2026-09-16 and
  already resolved by API Sheriff through `cui-quarkus-parent` 1.7.5 (commit 799976a). PLAN-13's
  cui-http gate is gone; it now waits only on PLAN-15 landing (shared surface).

## Superseded 12-plan decomposition

Superseded by the 2026-09-15 aggregation decision (4 plans, then 9 after the downstream drains), which
stays in `epic.md`. These three bullets record the first cut and why it was made.

- 2026-09-15 — Workstream cut: 5 workstreams (defect fixes, routing primitives, application portal,
  session and scopes, security headers) instead of the 7 the drafting pass proposed. Alternative (one
  workstream per theme incl. single-plan query-validation and scope workstreams) rejected as
  fragmentation without charter value.
- 2026-09-15 — Plan mapping: 12 plans. The drafted 4-item routing bundle (AS-3/4/11/12) was split into
  PLAN-04 (AS-3 + AS-4, high/medium) and PLAN-12 (AS-11 + AS-12, both low) so low-priority items do not
  ride with high-priority work; they share surface and are sequenced. AS-14 split into PLAN-05
  (additive scopes) and PLAN-09 (scope step-up). AS-5 + AS-6 bundled (PLAN-03, same session-stage
  surface). AS-14 "stage 2" (per-endpoint token narrowing) and AS-1 "stage 2" (visible_when, breaker
  state) deliberately not staged.
- 2026-09-15 — Split guard: PLAN-04 and PLAN-07 carry five deliverables each; both proceed unsplit —
  their parts (schema, resolution, dispatch, validation, tests/docs) cannot ship independently to any
  observable benefit.
- 2026-09-15 — Drafted PLAN-02 wrongly included the consumer's `app`-anchor filter revert and a consumer
  integration check as deliverables; removed. External dependencies (`cui-http` for AS-13, the token
  client engine for AS-14, the token-validation library for AS-7/AS-10) are verify-first clauses,
  never in-repo implementation; any dependency bump needs explicit user approval.

## Header-matcher defects, resolved by PLAN-18

> ↪ **RESOLVED 2026-09-24 by PLAN-18** (#346 / f6067588): names are normalised once at the route-compile
> seam with `toLowerCase(Locale.ROOT)`, `present: false` requires absence and composes under AND, and the
> boot validator now judges matchers exactly as the runtime evaluates them (ADR-0053, ADR-0054). Record:
> `landings/PLAN-18.md`. Was: names compared case-sensitively against a lower-cased request map, and
> `present: false` constrained nothing while the boot disjointness check treated it as distinguishing
> (source: inbox `kidicap-gateway-downstream-004.md`).

## Duplicate ADR-0053, resolved by #367

> ↪ **RESOLVED 2026-10-02 by PR #367** (`fix(adr): resolve ordinal 0053 collision and add contract
> guards`), independently of this epic: `doc/adr/` now carries ONE 0053, the header-matcher ADR moved to
> 0056, and the PR added contract guards against a repeat. **PLAN-20's deliverable 9 (the renumber) is
> therefore RETIRED** — it would re-do settled work. What is NOT fixed is the blind gate: `manage-adr
> scan` still omits the duplicate population on executor 0.1.1826, so confirm the corpus by listing
> `doc/adr/`, never by that payload. Was:

- **`main` carries TWO ADR-0053 files** — `0053-A_header_matchers_name_is_normalised…` (#346, PLAN-18) and
  `0053-Portal_templates_render_on_a_standalone_Qute_engine…` (#348, which renamed it from 0050 after #341
  had taken 0050; that file is the portal ADR `landings/PLAN-16.md` recorded as ADR-0050). So the ordinal
  has now collided **twice** under concurrent plans, and the second collision is live on `main`. One file
  needs renumbering and the allocator needs to stop handing one ordinal to two plans — repository-source
  work, so a plan's or an operator's, not the orchestrator's. **FOLDED 2026-09-24 into PLAN-20 as
  deliverable 9** (it already authors an ADR and already declares `doc/adr/`, so the fold added no file
  surface); the entry stays open until PLAN-20 lands. PLAN-22's pre-merge duplicate gate was waived over
  this and ALSO returned no verdict, because `manage-adr scan` omits the duplicate population from its
  success payload (plan-marshall lesson `2026-09-24-07-001`) — so confirm the corpus by listing
  `doc/adr/`, never by that payload. — observed 2026-09-24 by the orchestrator, not reported by any plan

## Egress-allowance duplication, resolved by PLAN-17

> ↪ **RESOLVED 2026-09-23 by PLAN-17** (#345 / c1b09c7): the allowance is derived from the `jwks.url`
> host on absent/empty, and blank entries, `host:port` entries and a hostless `jwks.url` now abort
> startup with `CONFIG_INVALID`. Record: `landings/PLAN-17.md`. Was: `allowed_egress_hosts` duplicates the
> JWKS URL host — a blank entry boots and fails later, a `host:port` entry is silently inert (source:
> inbox `kidicap-gateway-downstream-003.md`).

## NO_PLAN sentinel fails the next gate, resolved in plan-marshall 0.1.1855

> ↪ **RESOLVED 2026-10-06 by plan-marshall 0.1.1855**: `corpus cross-check` now excludes the sentinel
> before counting (`excluded_sentinel_plan_count: 1`) and reports `candidate_comparison_determinate: true`
> for this epic, so the `next` gate no longer fails closed on it and no operator override is needed. Was:

- `orchestrator corpus cross-check` (plan-marshall 0.1.1728) counts `.plan/local/plans/NO_PLAN` — the
  plan-less operations sentinel (`status.json` `metadata.sentinel: true`, no `references.json`) — as a
  live plan with no comparable surface. That sets `candidate_comparison_determinate: false`
  (`live_plan indeterminate: 1`) for EVERY candidate, so the `next` gate fails closed permanently in this
  repository. Not a collision; a plugin defect (the live-plan scan should exclude sentinels). Until fixed,
  each emit needs a recorded operator override naming the sentinel as the sole indeterminate candidate.
  Plugin-side fix, outside this epic. — observed 2026-09-22 after PLAN-14's landing

## Landings and drains of PLAN-27, PLAN-28 and PLAN-30 (2026-10-13 to 2026-10-14)

> ↪ **Relocated 2026-10-26** (cleanup at `54f82f03`) from `epic.md` § Decisions: PLAN-27, PLAN-28 and PLAN-30 shipped; their drains, folds and resolved defects are closed. The text below is the original, moved verbatim.

- 2026-10-14 — **PLAN-30 shipped** as PR #448 / b7b98699 (gateway-closed HTTP/1.1 upstream connections
  are closed abortively, `SO_LINGER 0` on the default upstream client, ADR-0066 Amendment A1; the
  gateway's own upstream reset no longer logs at ERROR and does not count against the breaker; the
  upload benchmarks' backend now reads the body; 7/7 deliverables; 16h38m wall, 6.5M tokens). Landing
  record: `landings/PLAN-30.md`; `landing-check` reports it complete. Corroborated against
  `ci pr view 448`, the merged diff (13 files), the client option at `GatewayEdgeRoute.java:2382` and
  ADR-0066 A1. Post-merge benchmark (run 38565585855) green, but it no longer covers the early-answer
  path; the fix's load evidence is one local run (51,198 `uploadSmall` iterations, error rate 0).
  - **Merged over this epic's own hold.** #453 recorded "must not merge until fixed" for an intermittent
    `Http2EarlyResponseResetIT` hang; the plan merged an hour later on a green merge-queue run and filed
    #455. The hold lived only in `epic.md`. Lesson `2026-10-14-13-003`.
  - **Drain (6 messages, 2026-10-14):** `-002` promoted as `2026-10-14-13-001` (phase-3-outline: operator
    answers not written back into the outline); `-003` promoted as `2026-10-14-13-002` (api-sheriff: a
    catch-all exception drop justified for one protocol path); `-001` folded into `2026-10-12-16-001`,
    `-004` and `-005` into `2026-10-13-06-004` (recurrences); `-006` reconciled.
  - **Not emitted:** the operator asked for analyze, then rebase and cleanup. PLAN-29 needs `cleanup`
    first.
- 2026-10-13 — **PLAN-28 shipped** as PR #437 / 82f2d7d8 (`runRetry` guarded so the JWKS retry sequence
  survives an unanticipated throwable; WARN 137 `JWKS_REFRESH_FAILED`; the refresh window and grace
  deadline moved to a monotonic clock, ADR-0063 Amendment A1; documentation rows plus a contract test
  guarding them; `BffReservedPathPrecedenceIT`'s flakiness traced to a docker-assigned management port
  and fixed; 8/8 plan deliverables; 7h03m wall, 6.0M tokens). Landing record: `landings/PLAN-28.md`;
  `landing-check` reports it complete. Corroborated against `ci pr view 437`, the merged diff (14 files)
  and `ci checks status` (35 checks, success, **post-merge benchmark green**, run 38407570839).
  - **Two deliverables are diagnoses without a fix.** `GatewayEdgeFramingCorpusTest` did not reproduce
    and stays unexplained. The `upload_small` failure turned out to be two failures: the original
    (#433's red run) was fixed by #431 from outside the plan; a second, introduced by #431, was found on
    the merged branch and filed under the STOP rule.
  - **Drain 6** (2026-10-13, at 48e8d5a6): 8 messages scanned, 8 archived, 0 invalid. Inbox EMPTY
    (live 0, no closed sender, invalid 0).
    - `-001` (finding, early upstream answers exhaust local ports and open the circuit breaker):
      **staged as PLAN-30** (`early-answer-upstream-port-exhaustion`, WS-02). The orchestrator
      corroborated the code and ADR-0066's stated consequence; the measurements are the sender's.
    - `-002` promoted as lesson `2026-10-13-14-001` (`api-sheriff`); `-003` as `2026-10-13-14-002`
      (`integration-tests`); `-005` as `2026-10-13-14-004` (`documentation`).
    - `-004` promoted as `2026-10-13-14-003` and `-006` as `2026-10-13-14-005` (both plan-marshall).
    - `-007` (guessed verbs and flags again): **folded** into lesson `2026-10-13-06-004` as a
      recurrence one plan later; adds no file surface.
    - `-008` (landing): reconciled.
  - **Resolved and removed from Open Defects:** the missing `runRetry` guard (#437) and #433's failed
    benchmark run (its cause fixed by #431; the two runs since are green).
  - **PLAN-28's row carried the wrong plan id** (`jwks-refresh-follow-ups`, stamped by another session);
    corrected to `plan-28-jwks-refresh-follow-ups`, the value in the landing's own facts.
  - **The ledger checkout was 7 commits behind `origin/main`** when this drain started, and another
    session had landed this epic's `running` row and anchor through #436 and #440. This session's own
    unlanded copies of those three files were dropped as superseded and the checkout fast-forwarded
    before any write.
  - **Folds:** PLAN-26's next-free ADR ordinal hint corrected to 0067 (0066 taken by #431); adds no
    file surface.
  - **Not emitted:** the operator asked for analyze and land only. Next candidate is PLAN-30.

- 2026-10-13 — **PLAN-27 shipped** as PR #433 / 128fd07e (M-62 pinned by the new `BffUnboundTokenResponseIT`;
  M-64 completed by one assertion in `BffRefreshScopeWireIT`; ADR-0064 removes the per-route
  `upstream.circuit_breaker` block, ADR-0065 records the test-port topology; five audit findings
  dispositioned; four hygiene items; 9/9 plan deliverables; 4h37m wall, 5.8M tokens). Landing record:
  `landings/PLAN-27.md`; `landing-check` reports it complete. Corroborated against `ci pr view 433`, the
  commit being the tip of `origin/main`, and the merged diff (28 files).
  - ⛔ **The post-merge benchmark run failed** (run 38307102339, `upload_small`, 15.66% errors, HTTP/2
    `GOAWAY` with "Maximum number of RST frames reached"). Cause not established; #433 changes no
    dispatch code and the four runs before it were green. Recorded as an Open Defect and **folded into
    PLAN-28 as deliverable 8**; expected surface updated in the same edit (+2 entries:
    `upload_small.js`; `httpbin.yaml` and `benchmarks/pom.xml` as a hypothesis).
  - **Drain 5** (2026-10-13, at 128fd07e): 9 messages scanned, 9 archived, 0 invalid. Inbox EMPTY
    (live 0, no closed sender, invalid 0).
    - `-001` (finding, four upstream keys parse and act on nothing): corroborated, **staged as PLAN-29**
      (`upstream-inert-keys`, WS-02).
    - `-002` promoted as lesson `2026-10-13-06-001` (a guard narrowed, its prose claim left); `-003`
      **folded** into that lesson as its cost (it is the same defect's procedural consequence); adds no
      file surface.
    - `-004` promoted as `2026-10-13-06-002`; `-005` as `2026-10-13-06-003` (both `documentation`).
    - `-006` promoted as `2026-10-13-06-004` (plan-marshall, guessed verb); `-007` **folded** into it as
      the second occurrence (guessed flag); adds no file surface.
    - `-008` promoted as `2026-10-13-06-005` (plan-marshall, finalize re-runs after a doc-only commit).
    - `-009` (landing): reconciled.
  - **Resolved by #433 and removed from Open Defects:** the inert `circuit_breaker.reset_ms` key
    (removed, ADR-0064) and PLAN-25's unrun `adr-propose` plus five untriaged audit findings.
  - **Folds:** PLAN-26's next-free ADR ordinal hint corrected to 0066; PLAN-28 re-grounded at 128fd07e
    (both verdicts re-stamped; #433 touches none of its main-source or edge-test files).
  - **PLAN-28 emitted** the same day, after this ledger landed. In-flight set empty at the gate.

## Staging, emission, drains and landings of 2026-10-12 (PLAN-24, PLAN-25, PLAN-27, PLAN-28)

> ↪ **Relocated 2026-10-26** (cleanup at `54f82f03`) from `epic.md` § Decisions: PLAN-24, PLAN-25, PLAN-27 and PLAN-28 shipped; drains 3 and 4 are archived. The text below is the original, moved verbatim.

- 2026-10-12 — **PLAN-24 shipped** as PR #430 / c013781d (bounded single-flight JWKS refresh on an
  unknown key id, three new `jwks` keys, a rate-limited WARN, `JwksKeyRotationIT`, ADR-0063; 4/4 plan
  deliverables; 6h56m wall, 7.8M tokens). Landing record: `landings/PLAN-24.md`; `landing-check` reports
  it complete. Corroborated against `ci pr view 430`, the commit being the tip of `origin/main`, and
  `ci checks status` (35 checks, success, **post-merge benchmark green**, run 38268812353).
  - **The publish rule is an approximation, shipped by operator decision.** A refreshed key set is
    published only when it holds the key id that triggered the refresh, because token-sheriff 0.9.6
    cannot list a key set's key ids. Invented key ids can delay pick-up of a genuine rotation until the
    background refresh; no invalid token is accepted. The upstream accessor request is filed as cuioss/TokenSheriff#801 (2026-10-13).
  - Declared surface 16 entries, realized 22 files (8 undeclared, 4 untouched): 1.4x, against 3x to 5x
    for the earlier landings measured. The first measurement taken after a same-day re-grounding of the spec.
- 2026-10-12 — **Drain 4: 15 messages, 15 archived, 0 invalid.** One landing reconciled. 13 candidate
  lessons PROMOTED (`2026-10-12-16-001` to `-013`: eight for plan-marshall components, filed with
  `--allow-foreign-store`; five for this project — messages 004 and 005 under `documentation`, 006, 009
  and 011 under `api-sheriff`, because the store refuses the `api-sheriff:<area>` components the sender
  wrote). None duplicates a lesson already in the store. Message 012 (`runRetry` lacks the guard
  `runRefresh` got) STAGED as PLAN-28.
- 2026-10-12 — **PLAN-28 staged** (WS-01, 6 deliverables): the `runRetry` guard, a log record on an
  unanticipated `runRefresh` failure, the wall-clock decision, the documentation rows PLAN-24 did not
  check, three simplify leftovers, and the diagnosis of the flaky `GatewayEdgeFramingCorpusTest`. One
  production change, in `auth/`; no other staged spec touches `RetryingJwksLoader`.
- 2026-10-12 — **PLAN-28 widened by operator request: a second possibly flaky test.** Deliverable 7
  asks whether `BffReservedPathPrecedenceIT` is flaky (one local failure in a full run during PLAN-24,
  green on a targeted re-run; never red in CI). Reproduce first, in a full run. Expected surface +1 entry
  (10 → 11). 7 deliverables.
- 2026-10-12 — **PLAN-27 re-grounded at c013781d for its emit; one deliverable is already done.** All
  nine claims stamped. Its M-64 hypothesis is CONTRADICTED: `BffRefreshScopeWireIT` already drives the
  scope-driven refresh through the gateway on the stub. Deliverable 2 shrinks to one added assertion (no
  authorization request is made) plus naming the test as the evidence. The nginx hypothesis is also
  contradicted for the one file named; the remaining tag-only references are located and
  `integration-tests/docker-compose.yml` joins the declared surface (11 → 12 entries).
- 2026-10-12 — Fold, adding no file surface: PLAN-26's next-free ADR ordinal hint corrected to 0064
  (0063 is PLAN-24's ADR).
- 2026-10-12 — **PLAN-27 emitted and marked launched** (`auto_emit`), after the ledger landed so the
  re-grounded spec is the one on `main`. In-flight set empty: no live plan directory, and no sibling
  epic row on `origin/main` is launched or running. Second slot left EMPTY: PLAN-28 overlaps PLAN-27 on
  `doc/adr/` and PLAN-26 on `doc/adr/`, and the WS-04 verdicts are stale.

- 2026-10-12 — **PLAN-25 shipped** as PR #408 / b7f937d3 (the ten downstream-documented properties at
  IT level; 11/11 plan deliverables; 35h01m wall, 11.7M tokens). Landing record: `landings/PLAN-25.md`.
  The first landing since the ledger relocation to arrive over the inbox channel, and `landing-check`
  reports it complete. Corroborated against `ci pr view 408` and the commit's ancestry on `origin/main`.
  - **The post-merge benchmark FAILED and stayed red for nine merges.** The pending-login flood shipped as
    a k6 goal that had never run against a stack; inside the compose network it sent `Host: api-sheriff`,
    and the gateway answers its reserved login path only for the host of `oidc.redirect_uri`. #427 moved
    the flood into the suite as `BffPendingLoginBoundIT`; the benchmark is green again (run 38073671464).
    Not a gateway defect. The plan's own PR had listed "M-41 against a stack" as an unticked box.
  - **The tests-only rule bent once**, by operator decision: `Retry-After: 5` on the open-circuit `503`.
    The spec's STOP-and-file rule was not followed for that row.
  - **D5's blocked rows shipped** by a scoped, named exemption in `ItProfileConfigBindingWiringTest` —
    the "decision, not a test detail" the 2026-10-05 cleanup said it needed, taken by the operator.
  - **The override pairing with `api-sheriff-0-2-0/PLAN-V02-01` collided as predicted, plus once in a way
    no surface can predict** — see the new Watch on the integration job's wall-clock.
- 2026-10-12 — **Drain 3: 18 messages, 18 archived, 0 invalid.** One landing reconciled; 15 candidate
  lessons PROMOTED to the lessons corpus (`2026-10-12-07-001` to `-015`: ten for plan-marshall components,
  filed with `--allow-foreign-store`, five for this project's own components); one DISCARDED (`-006`, the
  gate rewriting 282 untouched files — fixed once on `main` by #415); `kidicap-gateway-downstream-013`
  STAGED as PLAN-27. Promotion over discard, unlike 2026-09-21: the corpus now holds project-component
  lessons (`2026-10-02-12-007`, `-008`), so the earlier "not that shape" ground no longer holds. Message
  `-014` was promoted with a marked correction — its sender flagged one of its own observations as wrong,
  and the orchestrator re-ran the three `pr comments` argument forms to confirm.
- 2026-10-12 — **PLAN-27 staged** (WS-02, 5 deliverables): the downstream's two new IT requests (M-62
  unbound DPoP token response refused; M-64 scope-driven refresh through the gateway) plus PLAN-25's
  leftovers — the two decisions `adr-propose` never saw, the five security-audit findings left pending
  triage, and the test-hygiene items #408 names. Alternative considered: fold M-62/M-64 into PLAN-24 or
  PLAN-21 because they share the IT directory — rejected, neither is about JWKS or the login flood.
- 2026-10-12 — **PLAN-24 emitted and marked launched** (`auto_emit`). The in-flight set is empty
  repo-wide: on `origin/main` PLAN-V02-01 is `shipped` (#409/#410/#412) and no sibling row is launched or
  running. PLAN-24's six claims were re-checked and re-stamped at `fdcfaeb3`, all corroborated. Its
  Expected Surface gained `OneOffGatewayContainers.java` and the topology document (14→16), because every
  test-started container now goes through that harness and its contract-tested port table. Second slot
  left EMPTY: every other staged spec overlaps PLAN-24 (PLAN-26 on 3 entries, PLAN-27 on 4, PLAN-21 on 7,
  PLAN-20 on 10). ⚠ The gate was read as the standard states it — disjointness against plans IN FLIGHT.
  Read literally, `orchestrate.md` refuses any candidate with any overlap row, and every spec here has
  rows against shipped and merely-staged specs, so that reading can never emit anything in this epic.
- 2026-10-12 — Folds, both adding no file surface: PLAN-21 told that the flood test exists and must be
  amended, not duplicated; PLAN-20 given the downstream's two step-up observations (`step_up_url` returns
  to the API URL; under PAR an unknown scope is refused at the push as `400 invalid_request`). ADR
  next-free ordinal corrected again, 0062→0063, in PLAN-24 and PLAN-26.

## Cleanup passes of 2026-10-05 and 2026-10-06

> ↪ **Relocated 2026-10-26** (cleanup at `54f82f03`) from `epic.md` § Decisions: two earlier cleanup passes, superseded by the 2026-10-26 pass. The text below is the original, moved verbatim.

- 2026-10-06 — **Cleanup at `6788bdae`: 28 claims re-grounded across the five staged specs, none newly
  contradicted, four specs corrected.** Twenty commits had landed since the last pass (`35f2bb37`), three of
  them releases (0.2.2, 0.2.3 and 0.2.4 are tagged; trunk is 0.2.5-SNAPSHOT). What moved:
  - **The ADR ordinal guidance went stale again.** 0060 (dispatch framing, #385) and 0061 (offline config
    validation, #387) are taken, so **0062 is next free**. PLAN-24 and PLAN-26 both said 0060 and now say
    0062, each with a note that the figure has gone stale twice and must be re-listed before allocating.
  - **PLAN-20's replay seam was rewritten underneath it, and is still absent.** #385 and #386 changed
    `DispatchStage` by +629/−90; the body still streams with no replay buffer, and the class javadoc now
    states that a streamed request cannot be safely replayed once a byte has crossed upstream. ADR-0060
    was added to the spec's Expected Surface (29→30 entries, verified by membership in `corpus surfaces`)
    as required reading before deliverable 2.
  - **PLAN-26's threat-model line references moved, its content did not.** #386 added ~59 lines above the
    BFF section: the over-claiming Control line is now at 1930 and the summary row at 3014. The spec
    carries the new positions and says to locate by text.
  - **PLAN-25 and PLAN-21 are unchanged in substance.** The IT tree and the compose file are untouched
    since `35f2bb37` apart from the new `ValidateConfigImageIT`; `bff/`, `auth/`, `BffRuntimeProducer`,
    the schemas and the config model are untouched too, which is why 14 of the 28 verdicts rest on "file
    not in the diff" rather than on a re-read.
  - Duplication cross-check: **zero** shared-origin matches over 24 sibling specs in 2 epics
    (`api-sheriff-0-2-0`, `api-sheriff-0-3-0`) and an empty live plan set; nothing superseded, nothing
    redistributed. ⚠ The FILE overlap with those two epics is broad — every staged spec here shares
    files with several of theirs (`doc/configuration.adoc`, `doc/adr/`, `BffRuntimeProducer`, `auth/`,
    the IT compose file) — so `next` must be read against their queues, not only this one.
  - The 30 verdicts on SHIPPED specs were left at their old shas and read stale by design: a shipped
    spec's premise is settled by its landing, not by re-grounding.
  - Executor regenerated from plan-marshall 0.1.1826 to 0.1.1855 (local, git-ignored) because the `land`
    verb did not exist in the old one; `marshal.json` is still at 0.1.1818 and its reconcile is an
    operator action (`/marshall-steward upgrade`). The shared ledger worktree was on
    `chore/orchestrator-cleanup-1005`, which the new store seam refuses; it was clean and fully contained
    in `origin/main`, so it was switched to a fresh `chore/orchestrator-ledger` cut from `origin/main`.

- 2026-10-05 — **Cleanup at `35f2bb37`: 58 claims re-grounded, three contradicted, three specs narrowed.**
  Five commits had landed since the last pass, two of them on the staged specs' own surfaces (`e8db85bf`
  PAR/DPoP, `35f2bb37` which removed 102 `-Djavax.net.ssl.trustStore` lines from the IT compose file and
  added a guard forbidding `oidc_verify_hostname`). What moved:
  - **PLAN-24's outline fork CLOSED, in the favourable direction.** The earlier hypothesis put the
    non-fetching read and its retry wrapper both in token-sheriff. Half was wrong: `RetryingJwksLoader` is
    the gateway's OWN `auth/` class, so the bounded unknown-`kid` fetch is in-repo work with no library
    fork, and `refresh_interval_seconds` is a pass-through of a config field the library already has.
  - **PLAN-25 lost one deliverable and had one blocked.** D10 is obsolete (the javadoc it would correct is
    already accurate). D5's M-50/M-52 are blocked as filed: the new `ItProfileConfigBindingWiringTest`
    forbids the very keys and JSSE arguments those fixtures need, so relaxing TLS now requires amending a
    deliberate guard — a decision, not a test detail. Eight deliverables stay live.
  - **PLAN-26 shrank because PLAN-23 had already done most of it.** The threat model already carries the
    "Not delivered: token revocation at logout" paragraph and the accepted cookie-mode residual, both from
    PLAN-23's own merge. The over-claim that remains is two lines — the Control line (1871) asserting
    refresh-token-family revocation, and the summary row (2955) reading `COVERED (server)` with no caveat.
    Deliverable 3 dropped. The security point is undiminished and the fix is now two lines.
  - **The retired-path defect was found in this epic's OWN staged specs and fixed.** PLAN-20 and PLAN-21
    still carried `/plan-marshall task="implement .plan/local/orchestrator/…"` hand-off commands. That is
    precisely the pointer form the current tooling classifies `unrecognised_id`, and precisely what made
    PLAN-23 finish with `emit-landing: not orchestrated`. Emitting either spec from the old path would have
    repeated it. Both corrected, each carrying a note saying why; the SHIPPED specs keep their original
    paths because they are frozen records of what was actually emitted.
  - Surface corrections applied and verified by re-reading the parser: PLAN-20 22→29 entries (the
    `DispatchStage` body-streaming seam, `TokenRefreshCoordinator`, `OidcConfig.StepUp`,
    `ApiSheriffLogMessages`), PLAN-21 14→18 (incl. the spec naming the WRONG schema for `rate_limit` — it
    is per-route in `endpoint.schema.json`, not `gateway.schema.json` — and PAR now pushing to the IdP
    BEFORE the pending store, so an admission cap must sit ahead of `authorize`), PLAN-24 12→14, PLAN-25
    4→8, PLAN-26 6→9.
  - Duplication cross-check: **zero** shared-origin matches across 3 epics and the live plan set; the file
    overlaps are all against the ARCHIVED `deployment-configurability` epic (1–6 mostly-doc files each),
    so nothing is superseded.
  - ADR ordinals: 0058 (PAR/DPoP) and 0059 (routing) are now taken, so **0060 is next free** — every spec
    that warned about 0053 was carrying stale guidance and now says so.

## Aggregation into four plans, AS-13 and the CR/LF decision (2026-09-15)

> ↪ **Relocated 2026-10-26** (cleanup at `54f82f03`) from `epic.md` § Decisions: PLAN-13 to PLAN-16 shipped; the cui-http change was released. The text below is the original, moved verbatim.

- 2026-09-15 — **Aggregation (operator request):** the 12-plan cut was too fragmented; the operator
  authorized up to 12 deliverables per plan. Re-decomposed before any launch into 4 plans along shared
  surfaces: PLAN-13 defect fixes (AS-7, AS-10, AS-13; 10 deliverables), PLAN-14 session and scopes (AS-5,
  AS-6, AS-14; 11), PLAN-15 routing and headers (AS-3, AS-4, AS-8, AS-9, AS-11, AS-12; 11), PLAN-16
  application portal (AS-1, AS-2; 9). Order 13 → 14 → 15 → 16. Workstreams reduced to 4: WS-05 security
  headers merged into WS-02; AS-9 moved from WS-01 to WS-02. Superseded specs PLAN-01..12 and the WS-05
  charter relocated verbatim to `superseded/` subdirectories (never deleted). The queue was re-seeded from
  empty (bulk `plans` reset, then one `queue --add-row` per plan) because nothing had launched and no row
  held a result. Mitigation for aggregating externally gated items: each spec states that a gated item
  ships as a documented gap plus inbox finding while the rest of the plan lands. Supersedes the 12-plan
  mapping and the 5-deliverable split-guard entries above.
- 2026-09-15 — AS-13 re-grounded against cui-http 3.0 and `main`: the main fix is API Sheriff handing over
  raw encoded values (it currently decodes twice, and what it checks differs from what it forwards).
  cui-http `main` already has #210/#217. The source's "add `%` to the query set" is rejected.
- 2026-09-15 — **CR/LF decision (operator): option (a).** A cui-http option to reject decoded CR/LF in
  `PARAMETER_VALUE`, enabled by API Sheriff `strict`; requested as cuioss/cui-http#236, which the operator
  implements right away. Rejected: (b) an API Sheriff-only check (duplicates decoding knowledge outside the
  library that owns it); (c) accepting the carve-out (a gateway cannot know whether a backend reflects values
  into headers). PLAN-13 builds against cui-http `3.1-SNAPSHOT` for local integration (operator-approved
  version override) once #236 is merged.

## PLAN-15 shipped (2026-09-17)

> ↪ **Relocated 2026-10-26** (cleanup at `54f82f03`) from `epic.md` § Decisions: PLAN-15 shipped and reconciled. The text below is the original, moved verbatim.

- 2026-09-17 — **PLAN-15 shipped** as PR #320 / 93a4b3e (AS-3, AS-4, AS-8, AS-9, AS-11, AS-12; 11/11
  deliverables; 48h27m, 10.4M tokens). Landing record: `landings/PLAN-15.md`. The row's `pr` was stamped
  **#320**, not the `#310` the landing facts carried — `create-pr` recorded a PR that was later closed,
  and the merge was corroborated against `origin/main`.

## Drain 2 and the landings of PLAN-13 and PLAN-14 (2026-09-17 to 2026-09-22)

> ↪ **Relocated 2026-10-26** (cleanup at `54f82f03`) from `epic.md` § Decisions: PLAN-13 and PLAN-14 shipped and reconciled. The text below is the original, moved verbatim.

- 2026-09-17 — Drain 2: 5 messages. PLAN-15's landing reconciled; `-008` folded into PLAN-14; `-006`+`-009`
  staged as PLAN-20; `-007` staged as PLAN-21. Queue: 8 staged, 1 shipped.

- 2026-09-21 — **PLAN-13 shipped** as PR #334 / 3abc370 (AS-7, AS-13, AS-10; 10/10 deliverables; 73h35m,
  8.3M tokens; 0 Sonar new-code issues). Landing record: `landings/PLAN-13.md`. **Post-merge verification
  done by the orchestrator** (the plan could not observe it): the main-branch Maven Build for 3abc370 is
  green including `deploy-snapshot`, and the PR-attached benchmark run succeeded.
- 2026-09-21 — Both PLAN-13 candidate lessons **discarded as out of epic scope**, each recorded where it
  belongs instead: the api-sheriff Sonar-budgeting hint is a working practice for the remaining plans
  (Watches) and owes an `architecture enrich insight --module api-sheriff` call the orchestrator does not
  make; the `ci-verify` build-profile mismatch is project tooling configuration (Open Defects). Promote
  was rejected for both: the lessons corpus takes `bug` / `improvement` / `anti-pattern` /
  `arch-constraint` for a plugin component, and neither candidate is that shape.

- 2026-09-22 — **PLAN-14 shipped** as PR #337 / 3e3addc (AS-5, AS-6, AS-14 incl. the active-scope refresh;
  8/8 plan deliverables; 10h58m wall, 8.5M tokens; 0 Sonar new-code issues; ADR-0048, ADR-0049). Landing
  record: `landings/PLAN-14.md`. Corroborated against `ci pr view 337` and `ci checks status` (31 checks
  green, including the post-merge benchmark the plan's wait timed out on). Unplanned but in scope: a
  `sameOrigin` control-character fix closing a `/%09/evil.com` open redirect, and a sealed-cookie format
  reset (9→10 fields) that forces one re-login after upgrade. PLAN-19's and PLAN-20's dependency on
  PLAN-14 is now satisfied. The operator reported the completion before the drain ran; the ledger still
  said `launched` because the orchestrator was not told the plan had started.

## Verification-currency gaps on the PLAN-13 and PLAN-15 merges

> ↪ **Relocated 2026-10-26** (cleanup at `54f82f03`) from `epic.md` § Open Defects: both plans shipped; the gap is a historical reading aid, not an open defect. The text below is the original, moved verbatim.

- PLAN-13 merged past a recorded review gap: the required `cuioss-review-bot` last reviewed 8f8d790 and
  was not re-triggered for the final commits; an operator authorization bound to d190d90 and to that one
  gap was recorded and consumed. CodeRabbit's fix commit (d190d90) was never re-reviewed (quota), and
  Sourcery refused on diff size. The finalize loop-back ceiling was also exceeded by one round, and
  `--force` replaced the review step's round-10 record with `done`. Nothing here contradicts the green CI
  and the zero Sonar new-code issues at d190d90 — it is a verification-currency gap, recorded so a later
  defect in this surface is read against it. — source: `landings/PLAN-13.md`
- PLAN-15 merged with seven head-dependent finalize steps recorded `done` at OLDER commits and not re-run
  on the merged head (quality gate, self-review, simplify, security audit, ci-verify, automatic-review,
  sonar-roundtrip). The merge rests on CI fully green at `e0e9fcf` (native ITs included) plus both review
  bots on that commit with no open threads. Not a code defect — a verification-currency gap to weigh if
  something surfaces in that surface later. — source: landing `landings/PLAN-15.md`

## cuioss-review-bot cannot be re-triggered, resolved by its removal

> ↪ **Relocated 2026-10-26** (cleanup at `54f82f03`) from `epic.md` § Open Defects: resolved 2026-10-20: the bot was removed (#493, #494) and CodeRabbit is the only required reviewer. The text below is the original, moved verbatim.

- **cuioss-review-bot (PR-Agent) cannot be re-triggered anywhere in the organisation.** Its on-demand
  `/review` fails org-side: the GitHub App token cannot reach `cuioss/pr-agent-settings` ("repository does
  not exist or is not accessible to the parent installation"), observed on #350 and on another PR at
  19:22 on 2026-09-23. ⚠ This is the **mechanism behind the "merge head not freshly reviewed" note on five
  of the seven plans in this epic** — it is not per-plan bad luck. The fix is an org-level App-permission
  change, outside this repository and this epic. Until then, every PR's re-review after a fix push depends
  on CodeRabbit's quota alone. — source: `landings/PLAN-22.md`

## Breaking BFF change #377 from outside the epic

> ↪ **Relocated 2026-10-26** (cleanup at `54f82f03`) from `epic.md` § Open Defects: PLAN-24 shipped and PLAN-20, -21 and -26 were re-grounded against it on 2026-10-26. The text below is the original, moved verbatim.

- **A breaking BFF change landed from OUTSIDE this epic: #377 (e8db85bf) requires PAR and DPoP and
  defaults to `private_key_jwt`** — 91 files, +14052/−725, ADR-0058. Not an AS item and not staged by this
  epic, but it reshapes the login surface every WS-04 spec targets. Re-grounded against it 2026-10-02:
  PLAN-21's claims all survive (PAR pushes the authorization request before the pending record is stored,
  but the store-then-mint-cookie order its claims 4-5 rest on is unchanged), and PLAN-20's claims survive
  too. ⚠ Treat it as a live input for PLAN-24 and PLAN-26: a DPoP-bound token changes what "relay the
  token" and "revoke at the IdP" mean. — observed 2026-10-02 by the orchestrator

## Cross-epic hold on api-sheriff-0-2-0, resolved by its closure

> ↪ **Relocated 2026-11-09** (cleanup at `c85817d9`) from `epic.md` § Watches: every sibling plan the hold names has shipped and `api-sheriff-0-2-0` is closed and archived. The text below is the original, moved verbatim.

- **Cross-epic hold (2026-10-14): `api-sheriff-0-2-0` reworks the edge pipeline and policy-block
  resolution before any further edge or config feature.** Operator ruling; sequence there:
  `PLAN-V02-24` (one resolution mechanism for every policy block, test builders) → `PLAN-V02-25`
  (decompose `GatewayEdgeRoute`) in parallel with `PLAN-V02-26` (split `ConfigValidator`). They start
  after this epic's PLAN-32 has landed. **PLAN-20, -21, -26 and -29 are held until the refactor plan for
  their surface lands** (config blocks → V02-24, edge → V02-25, boot rules → V02-26), then are re-grounded
  against the new seams before emitting. PLAN-31 (`auth/RetryingJwksLoader` only) is not held.
  **Update 2026-10-14 (#461, refactor design settled with the operator):** `PLAN-V02-24` and `PLAN-V02-26`
  were emitted in parallel and run now — they no longer wait for PLAN-32. `PLAN-V02-25` (edge) follows
  once V02-24 **and this epic's PLAN-32** have landed, so PLAN-32 now gates the edge refactor and with it
  PLAN-29. Release order for the held plans: PLAN-26 when V02-26 lands; PLAN-20 and PLAN-21 when V02-24
  lands; PLAN-29 when V02-25 lands. V02-24 first moves every policy block onto one resolution mechanism
  (gateway → anchor → endpoint → route) with the current chains, then applies per-block scope sets the
  operator decides at its outline **as explicit breaking changes** — re-grounding PLAN-20 and PLAN-21 must
  read those decisions, not only the new seams. The config records gain Lombok `@Builder`; tests stop
  constructing them positionally. A later `PLAN-V02-27` simplifies the tests in `config/`, `edge/`,
  `routing/` after the refactor.
  **Update 2026-10-15 (operator ruling, this epic's PLAN-32 landing analysis):** PLAN-32 shipped as #466,
  V02-24 as #465 and V02-26's first slice as #463. The release points above are **replaced** by the
  sibling's chain: validator slices V02-28 → V02-40..43, V02-44 → V02-25, then V02-23, then V02-27.
  **PLAN-20, -21, -26 and -29 stay held until that whole chain has landed**, then each is re-grounded
  (cleanup) before emitting. PLAN-31 is not under this hold, but the operator held it on 2026-10-15 over
  multi-file overlaps with the running V02-12 (8 files: docs, `JwksKeyRotationIT`), the parked V02-23 (8 doc
  files) and the running V02-44 (`RetryingJwksLoaderTest`, `doc/LogMessages.adoc`). Re-run the gate once
  V02-12's second PR and V02-44 have landed.
  **Update 2026-10-26 (cleanup at `54f82f03`): the chain has landed and the hold is lifted.** V02-28, V02-40
  to V02-43 (#485, #489, #502, #505), V02-44 (#476), V02-25 (#487), V02-12 (#450, #492), V02-23 (#515) and
  V02-27 (#520) are all shipped, plus V02-45 (#506), V02-46 (#513), V02-15 (#516), V02-22 (#512) and V02-04
  (#521). PLAN-20, -26 and -29 have been re-grounded and may be emitted subject to the gate (PLAN-21 is held
  for V02-06 by the operator's decision of the same day): the sibling
  runs V02-05, V02-06 and V02-20 (three of three slots) and the gate finds a 4 to 20 file overlap with each, so
  an emit needs a free slot and the operator's overlap answer. Never two WS-04 plans at once (PLAN-20, -21, -26).
  The reason for the PLAN-31 hold (V02-12, V02-23, V02-44) is gone for the same reason.
  **Update 2026-11-07 (sibling `api-sheriff-0-2-0` closed and archived; written on operator instruction by
  that epic's close-out session):** every sibling plan this entry and the 2026-10-26 decisions name has
  shipped — V02-05 (#526), V02-06 (#528), V02-20 (#527), V02-12 (#450, #492), V02-45 (#506), V02-48 (#544)
  — so **PLAN-21's hold condition (V02-06 shipped) is met** and no sibling plan is running. The "running
  siblings V02-05, V02-06 and V02-20" overlap statements above, at the 2026-10-26 decisions and in the
  PLAN-20, -21, -26, -29 and -31 specs are therefore stale: re-ground those specs (cleanup) against what
  V02-06 and V02-20 actually landed before emitting. The sibling's ledger is now at
  `.plan/archived-orchestrators/api-sheriff-0-2-0/`; its open work moved to `api-sheriff-0-3-0`.

## PLAN-32 landing and the 2026-10-15 holds

> ↪ **Relocated 2026-11-09** (cleanup at `c85817d9`) from `epic.md` § Decisions: PLAN-32 shipped as #466 and the holds were lifted 2026-10-26. The text below is the original, moved verbatim.

- 2026-10-15 — **PLAN-32 shipped** as PR #466 / 73233f1e, closing #455. The inbound HTTP/2 connection window
  is now sized to max concurrent streams × stream window, and streams are capped at 100 per connection.
  A 10 s request-body idle bound on HTTP dispatch resets the upstream request and answers `408`. ADR-0060
  amended. 6/6 deliverables; 22h22m wall, 10.3M tokens. Landing record: `landings/PLAN-32.md`;
  `landing-check` reports it complete. Corroborated against `ci pr view 466`, `ci checks status`
  (success), the merged diff (17 files), and issue #455 (closed). The spec's suspect `SO_LINGER 0` was
  refuted and stays in place. The real cause was flow-control windows interacting with the upstream pool.
  - **Drain (29 messages, 2026-10-15):** `-029` reconciled. `-020`/`-021`, `-026` and `-027` promoted to
    the API-Sheriff corpus as `2026-10-15-12-001`, `-002` and `-003`. The other 24 (`-001`..`-019`, `-022`..`-025`,
    `-028`) are plan-marshall process and tooling lessons. They were grouped into 13 messages and routed to
    plan-marshall's lessons-routing epic: sibling repository `plan-marshall`, inbox
    `.plan/local/worktrees/_orchestrator/.plan/orchestrator/lessons-routing/inbox/` (relative to that
    repository's root, written through its own `orchestrator inbox write --slug lessons-routing`), sender
    `api-sheriff-kidicap-gateway-requirements`, messages `-001`..`-013`. `-023` (the verification-feedback
    producer gap) went as a recurrence of plan-marshall's `lessons-routing-019` / PLAN-LB-24.
    **Standing rule (operator, 2026-10-15): every plan-marshall-related finding from this epic is
    routed to that inbox**, not promoted into this repository's corpus.
  - **Holds (operator, 2026-10-15):** PLAN-20, -21, -26 and -29 stay held until the sibling's whole refactor
    chain lands (Watches). PLAN-31 is held over its multi-file overlap with V02-12, V02-23 and V02-44.
    Nothing is emitted. **Lifted 2026-10-26**: the chain has landed (see the Watches update).

## Project config housekeeping (marshal.json provisioning, build queue cap)

> ↪ **Relocated 2026-11-09** (cleanup at `c85817d9`) from `epic.md` § Open Defects, on operator instruction. The provisioning half was fixed on 2026-11-09 (`manage-config sync-defaults` refreshed `provisioned_version` to 0.1.2073, uncommitted in the primary checkout at the time); the `build.queue.max_slots` half stays an operator action (`manage-build-server config migrate`). The text below is the original, moved verbatim.

- Project config housekeeping, both operator actions: `marshal.json` is older than the installed
  plan-marshall (remedy `/marshall-steward`), and its `build.queue.max_slots=2` is **ignored** in favour of
  the machine-wide cap of 5 — every build logs a `[BUILD-QUEUE] WARNING` (about 35 times in the PLAN-16
  run), and the remedy is `manage-build-server config migrate`. On a WSL host running native-image builds
  the effective cap is the one that matters. — source: inbox `plan-16-application-portal-012.md`

## Cleanups, landings and the PLAN-21 hold of 2026-11-09 and 2026-11-10 (PLAN-21, PLAN-26, PLAN-29)

- 2026-11-10 — **Cleanup at `ad00807d` (after PLAN-26 landed as #592).** Re-ground of the two staged specs: 12 claims
  re-stamped (PLAN-20 7, PLAN-31 5), 0 blocking; the 8 earlier verdicts on shipped or superseded specs are untouched.
  Corpus 20 rows and 20 specs, all `declarative`, no indeterminate surface, no duplicate (0 source-origin matches, 0 live
  plans). **Applied:** PLAN-20's banner re-grounded (anchors, the stale ordinals, the ADR-0081 and ADR-0018 constraints from
  #592, including the open `step_up_url` query echo) and four surface entries added (`GatewayException.java`, ADR-0081,
  ADR-0018, `SessionBinding.java`), verified by membership in `claimed[]` (53 to 57 entries). **Declined:** nothing
  superseded, nothing merged (A4/A5 found no candidate). PLAN-31 needs no edit: its source, ADR-0063 and `pom.xml` are
  unchanged since `2200ddb2`, only the threat-model residual moved (:1388-1394); the pin is 0.9.8 and TokenSheriff has no
  0.9.9 tag. Settled-narrative relocation deferred again (no confirmation asked this pass). Compaction ok (20 rows, 20
  specs, 21 pointers); archive drain refused; restart `not_ready` only on `registry_parity` (operator repin). PLAN-20 now
  passes both admission tests: determinate comparison, 0 blocking candidates, no in-flight plan, no blocking verdict.
- 2026-11-10 — **PLAN-26 landed and was reconciled** (analyze, inbox drain of 1 message, `origin/main` `ad00807d`). Shipped as
  #592 through the merge queue after the operator confirmed it running. Corroborated
  against the PR, the merge-group run, the review threads (none resolvable unresolved), the post-merge benchmark job
  (green) and the merged code (one read-only leaf; the points the orchestrator re-read are listed in the landing report). No blocker.
  D2 was implemented inside this plan as the operator decided on 2026-10-26; the failure semantics chosen are a latched WARN
  `ApiSheriff-147` plus DEBUG with exception types only. Three Open Defects are retired (BFF-09 over-claim, cookie-mode
  residual, two missing ADRs). Four layer-3 defects (all minor) and the layer-2 advisories are Watches and stage a fix plan
  only on the operator's word. **Next free ADR ordinal is now 0082, next free WARN id 148** (the spec banners that say
  0080 and 146 are stale; re-derive at write time). WS-04 now holds only PLAN-20. No operator decision was needed.
  — source: `landings/PLAN-26.md`
- 2026-11-09 — **PLAN-21 superseded by #581; PLAN-26 re-grounded and emitted; PLAN-20 and PLAN-31 re-grounded,
  not emitted** (cleanup at `2200ddb2`, then next). The operator's earlier decision was "hold, decide after #581"
  (the recommended option). #581 merged, so the decision came due. Positive account that closed PLAN-21's defect:
  `InMemoryPendingAuthorizationStore` purges expired records first, caps each source at 256 live records, evicts only
  that source's own oldest, and refuses at saturation with `503` + `Retry-After` (`ApiSheriff-145`);
  `PendingQuotaKeys` supplies the source; `BffPendingLoginBoundIT` proves the acceptance criterion. Superseded
  rather than kept-in-part because what #581 does not cover is not a buildable remainder of PLAN-21's design: the
  live-eviction WARN is moot (it refuses instead of evicting), and the rate limiter was named as a non-goal. Four
  gaps are recorded as a Watch for the operator to promote. Alternative not taken: keep PLAN-21 narrowed to the ADR
  and the PAR-before-admission ordering.
  PLAN-26 keeps its decided scope (bind logout revocation, 2026-10-26) and is emitted; PLAN-20 is sequenced after it
  because they share `BffRuntimeProducer`, the threat model and `doc/adr`.

- 2026-11-09 — **PLAN-29 landed and was reconciled** (analyze, inbox drain of 5 messages, origin/main `ab568dab`).
  Shipped as #586; corroborated against `ci pr view 586`, `ci checks status` (24 checks, success), the merged
  diff and the post-merge runs (Performance Benchmark `42620028579` and every push run for the merge commit
  green). The lane's landing message was complete (`landing-check`). The landing was read on three layers by one
  read-only leaf, and the orchestrator re-read the points it recorded: no blocker. The spec's "no edit needed"
  list for `endpoint-routes.adoc`, ADR-0008 and the 504 row was wrong and the lane's code review caught it. The
  four candidate-lesson messages (`-001`..`-004`) are plan-marshall tooling lessons and were routed to its
  `lessons-routing` inbox as `-014`..`-017` under the 2026-10-15 standing rule, then dispositioned `discarded`
  from this epic's corpus (no corpus entry, spec or queue row here). One minor layer-3 lead is a Watch.
  PLAN-21 stays held (below); #581 has merged, so the supersede decision is now actionable after a re-ground.

- 2026-11-09 — **PLAN-21 is HELD as a probable duplicate of `security-hardening-tier-1` PLAN-SEC-03**
  (operator, cleanup at `c85817d9`). Both fix the pending-authorization store's global oldest-first eviction
  (SEC-03: purge expired first, a per-source quota, refuse at capacity with `503`), over the same store, the
  same producers and the same `BffPendingLoginBoundIT`; the cross-check shares 12 files and no source-origin
  pointer, so the duplication is a reading of the two specs and PR #581's file list, not a tool verdict.
  PLAN-21 stays `staged` with a DO NOT EMIT banner in its spec; once #581 merges, re-ground it and supersede it if
  its acceptance criterion is covered. What #581 does not appear to cover: a WARN and metric on a live
  eviction (it refuses instead) and a login-initiation rate limit. Alternative offered: supersede now,
  declined because PLAN-SEC-03 is in another epic and #581 is unmerged, so the claim cannot be verified at HEAD.
  The same pass relocated three settled sections to `settled.md` on operator confirmation (the cross-epic hold
  watch, PLAN-32's landing with the 2026-10-15 holds, the config-housekeeping defect).

## Inbox drain of 2026-11-22 from security-hardening-tier-2 (all discarded)

- 2026-11-22 — **Inbox drain of 3 messages, all from the closing epic `security-hardening-tier-2` (`-001`, `-005`, `-006`), all
  discarded.** Each claim was read against `origin/main` first: the formatter-churn class is closed (#242, #415, #559, #618 are on
  `main`), the sender's last plans shipped (#647 `2335c81d`, #651 `a2ff139e`), and the one open defect it handed over (PLAN-SEC2-07's
  landing carried `effort=unknown`) is a plan-lifecycle runtime-stamp fact that nothing in this repository can close. No spec, no
  defect, no watch. The sibling epics `security-hardening-tier-1` and `-tier-2` are archived, and PLAN-SEC-06 is `shipped` (#607), so
  the 8-file overlap that held PLAN-33 back on 2026-11-15 is gone.

## Four inert upstream keys, resolved by PLAN-29

- **Four upstream keys parse and act on nothing**: `connect_timeout_ms`, `read_timeout_ms`,
  `retry.max_attempts`, `retry.idempotent_only` (read at 128fd07e: bound in `UpstreamConfig`, no reader;
  the guard uses a fixed 30 s timeout and two retries). The user guide marks them inert;
  `doc/architecture.adoc` and `doc/variants/01-base-gateway.adoc` do not. Staged as PLAN-29. — source:
  inbox `integration-test-evidence-follow-ups-001.md`, `landings/PLAN-27.md`

## Stale shared ledger worktree, resolved by a land resync

- **The shared ledger worktree was 23 commits behind `origin/main`** when this drain ran, so the sibling
  epics' queue rows it holds were stale: it showed PLAN-V02-01 as `launched` while `main` has it
  `shipped`. `corpus cross-check` and the `next` gate read the worktree, so they judged the in-flight set
  from stale rows; the orchestrator read the rows from `origin/main` by hand instead. The next `land`
  resyncs the tree. Mechanism (another session lands the sibling ledger from elsewhere and this tree is
  never pulled) is plugin-side. — observed 2026-10-12

## PLAN-31 surface_delta unmeasured, read by hand

- **PLAN-31's `surface_delta` is `unmeasured`** (the landing supplied no declared or realized paths), so the realized
  footprint was not reconciled by the machine; this analysis read the diff's six files by hand (all declared). — trigger:
  none; source: `landings/PLAN-31.md`

## Cleanup of 2026-11-22 at 226d9f3a and the PLAN-33-only emit

- 2026-11-22 — **Cleanup at `226d9f3a` (worktree rebased onto `origin/main`, 48 commits after the last pass), then `next`.**
  Re-ground of the three staged specs by three read-only leaves, one per spec: 58 claims (PLAN-20 7, PLAN-33 29, PLAN-34 22),
  42 corroborated, 11 unverifiable (TokenSheriff-side or live-IdP), 5 contradicted and rescoped in the spec (PLAN-20 the replay
  buffer, PLAN-33 two, PLAN-34 two), 0 blocking. **Applied:** a dated re-grounding banner under `## Expected Surface` of each of
  the three specs (next free ADR **0083**, next free WARN id **153**; every line anchor stale, locate by symbol) and 7, 5 and 16
  surface entries added, verified by membership in `claimed[]`; PLAN-34's two unresolved entries (bare file names) were fixed
  by re-writing them as full paths (`indeterminate_count` 0 before and after, all 22 specs `declarative`). **Declined:**
  nothing superseded or merged (no source-origin match, no live plan, gate population empty); `declaration: none named` on the three
  staged specs is flagged, not applied: it has no gate effect (`emit_allowed: true`) and the lane's outline resolves skills.
  Settled-narrative relocation done on the operator's confirmation: five Decisions entries (2026-11-09 and 2026-11-10: the cleanup,
  PLAN-26 and PLAN-29 landings, the PLAN-21 hold and its supersede) moved verbatim to `settled.md`. Compaction ok (22 rows, 22
  specs, 22 pointers); archive drain refused; restart `indeterminate` only on `registry_parity` (the executor is 0.1.2106, the
  registry pins 0.1.2184: regenerate the executor).
  **Emit.** `parallelization_scope` 2, nothing in flight, so two slots. PLAN-20 and PLAN-33 both pass the prep-ready, declared and
  disjointness tests and the cross-check is determinate, but they share 14 files, so the overlap prompt was asked: the operator
  chose **PLAN-33 only**, PLAN-20 held until PLAN-33 lands (recommended option; alternatives offered: both, or PLAN-20 only).
  PLAN-33 is recorded `launched` (`auto_emit` is true); it is not recorded `running`. PLAN-34 stays staged and BLOCKED: no
  TokenSheriff 0.9.10 tag exists (tags end at 0.9.9) and it depends on PLAN-33.

## Cleanup, handle-open and the 0.9.10 release and bump of 2026-11-23

- 2026-11-23 — **Cleanup then `handle-open` (threshold 90, knob).** Cleanup: corpus reconciles both ways (22 rows, 22 specs), no
  Done-when finding, no duplication; the A1 re-ground of PLAN-20 and PLAN-34 is DEFERRED until PLAN-33 lands (they share 14 and 23
  files with it and it rewrites the claimed surface; PLAN-33 is `running` and excluded). Four settled items relocated verbatim to
  `settled.md` on the operator's request (the tier-2 inbox drain, the four inert upstream keys, the stale ledger worktree note,
  PLAN-31 `surface_delta`); compaction ok, 26 pointers. Archive drain refused (no epic-wide quiescence signal). Restart `not_ready`:
  PLAN-33 running and `registry_parity` (registry 0.1.2139 / 0.1.2184 against executor 0.1.2184). `handle-open`: item 8 (the
  portal ADR, formerly named ADR-0050) decided by the orchestrator at confidence 93 — retired, the file introduced by #343 is
  `Accepted` as ADR-0053 (`doc/adr/0053-...adoc:15-17`). The threshold was then lowered to 75 at the operator's request (knob
  `orchestrator.decision_confidence_threshold`, was 90). Item 1 (PLAN-31's narrower publish rule) was put to the operator, who chose
  proposal 1: **accept the narrowing in writing**, no re-opening plan; ADR-0063 stays the place the cost is stated. Every other item
  stays open and is put to the operator one per turn.
- 2026-11-23 — **0.9.10 bump PR #658 MERGED and `main` pins 0.9.10 (operator session report, checked against GitHub).** Merged
  2026-11-23T11:40:10Z by the release bot as `4213eb1f`; two commits, `bfbd199d` (the bump) and `d65bcc97` (test fix and BOM-comment
  re-measure, `BffRuntimeProducerTest.java` and `pom.xml` only). The red CI was a test artefact, not a behaviour change: 0.9.10's
  `AuthorizationCodeFlow` owns a private, unused `ParClient`, which the test's reflection walk counted. The report also names an
  infrastructure flake (`generate-mtls-certificates`, `Stream closed`, green on re-run), one timing-test failure under concurrent
  load that passed in isolation and in CI, and a partial local native run (461 passed, 0 failed, hit the 50-minute limit); the CI
  integration job is the authoritative run and passed. **This supersedes the same day's entry below for the pin: the "bump cannot merge
  alone" finding is resolved by the test-only fix, and the PLAN-34 block is now PLAN-33 alone.** Open consequences, none recorded as
  a defect: (1) PLAN-33's PR #656 was built against the 0.9.9 pin and now sits behind a `main` that pins 0.9.10; its merge state read
  `CLEAN` when checked, but its CI ran against 0.9.9, so the landing message should say which pin it verified against; (2) PLAN-34 D2
  must delete the `gatewayParClients` exclusion and its control test when it adopts `authorizePushed`; (3) PLAN-20 re-ground after
  PLAN-33 is unchanged. Not applied: no PLAN-34 verdicts re-stamped, nothing emitted.
- 2026-11-23 — **TokenSheriff 0.9.10 released (operator report, verified); inbox drain found nothing.** The epic inbox is empty
  and PLAN-33's landing is still owed (`awaiting_plans: PLAN-33`, PR #656 open and clean, 44 files, no `pom.xml`). The release is
  real: tag `0.9.10` published 2026-11-23T07:17:44Z, `token-sheriff-bom` 0.9.10 is on Maven Central. `main` (`1f6dbfec`) still
  pins 0.9.9; the release workflow's bump PR #658 is open and RED on `BffRuntimeProducerTest` (the assembled runtime now reaches two
  pushed-authorization-request clients, not one), so it cannot merge by itself. **Applied:** dated release banner in PLAN-34's
  `## Expected Surface`, the PLAN-34 queue annotation, the resume anchor. **Not applied:** PLAN-34's 22 verdicts are not re-stamped
  (the 7 unverifiable TokenSheriff-side claims need the resolved jar, which the verify-first gate reads at outline), PLAN-34 is not
  emitted, and PLAN-20 stays held. PLAN-34's order against PLAN-33 is unchanged: PLAN-33 lands first, since both touch
  `BffRuntimeProducer` and the dependency decision of PLAN-33 D4.

## Batch B of the 2026-11-23 handle-open pass

- 2026-11-23 — **Batch B (operator: B1:1, B2:1, B3:1).** **B1:** eight release and downstream watches retired on the operator's
  confirmation that the 0.2.2 release-note and downstream actions are done (an operator-confirmed account, not re-read by the
  orchestrator; the 0.2.4 downstream report backs the notification half). One residual of the 0.2.4 report was kept as its own
  open watch (reserved-path defaults outside a build-time context path; Keycloak's extra `302`). **B2:** four entries on unobserved
  main-branch runs stay open, marked awaiting the operator's Actions check; the orchestrator cannot read push runs, and the
  operator has not yet reported any result. **B3:** seven entries accepted as outside this epic, each marked with where it is
  tracked; none retired or relocated. Open-item count after this batch: the product-gap defects and watches (batch C) remain.

## PLAN-34 emission, PLAN-33 landing and batch B2 (2026-11-24)

- 2026-11-24 — **Emit: PLAN-34 alone (operator answer to the overlap prompt).** `parallelization_scope` 2, nothing in flight, so two
  slots. PLAN-20 and PLAN-34 both pass the prep-ready test (no blocking verdict; every claim of both is stale after #656, and
  staleness never blocks), the declared test (both spec-skills declarations flagged only, `emit_allowed`) and the disjointness test
  against in-flight work (none). Emitting both would have shared 36 files; the operator chose PLAN-34 only. `auto_emit` is true, so
  PLAN-34 is recorded `launched`; launched to running stays operator-owned. PLAN-20 stays held: re-ground against the new `main`, take
  its outline decision, call the step-up result verifier. The re-ground of PLAN-34 is its own first step (verify-first read of the
  resolved 0.9.10 jar), as the Queue annotations say.
- 2026-11-24 — **`analyze`: PLAN-33 landed (#656, `6ea8bf31`) and was reconciled.** One inbox landing drained (incomplete at three
  optional-class keys, recorded as an Open Defect), a three-layer read by one read-only leaf, eight points re-read by the orchestrator,
  the rest recorded as leads. D4 was dropped by design, D1-D3 and D5 met; no blocker. The row is `shipped`, stamped `#656`,
  `landings/PLAN-33.md`, `plan-33-adapt-to-token-sheriff-0-9-9`. **Fix routing:** the new findings (L3-1 test gap, L3-2 Javadoc, L2-1
  logout-verifier WARN reason, L2-2 `destroyIfCurrent` test, `@since`, doc wording lag) join the DUE fix plan, which is still
  unstaged, so the proposed scope grows from nine to **twelve** deliverables (the spec cap), with the five held `RetryingJwksLoader`
  fixes that were to join later: re-group at staging, or split. The layer-3 defects were reported to the operator in the same turn.
  **Open consequence for the held fixes:** PLAN-33 changed `RetryingJwksLoader` (`getLoaderStatus`, `settleRefresh` neighbourhood), so
  the five fixes of item 2 must be re-read against the merged file at PLAN-34's re-ground before they are routed. **PLAN-34 and PLAN-20:**
  every claim of both is now stale against the new `main`; both need the verify-first re-ground, PLAN-34 against the resolved 0.9.10 jar.
- 2026-11-24 — **Batch B2 closed by the operator's Actions check.** The operator ran `.plan/temp/check-main-runs.sh`. Maven Build is
  GREEN with `deploy-snapshot` success on `5aa17338`, `3e3addc`, `69b322b`, `c1b09c7`, `f6067588` and `ad00807d`; Integration Tests
  is GREEN on `5aa17338`. Those four entries are retired in place. **Kept open (two residuals):** PLAN-18's Integration Tests run
  `35917940826` is RED (the known infrastructure failure, no test executed; re-run or accept as unverifiable), and the PLAN-26 lane
  wall-clock figure. The orchestrator did not read the runs itself; the account is the operator's output.

## PLAN-34 analyze, PLAN-20 and PLAN-35 re-ground, cleanup and land of 2026-11-25

- 2026-11-25 — **`analyze` then `cleanup` then `land` (operator: "analyze, do a full cleanup including settled and land").** **Analyze:**
  PLAN-34 landed (#663, `5b95b60b`) and was reconciled: merge verified through the CI abstraction, one inbox landing drained (incomplete at
  `effort`, an Open Defect), one read-only three-layer leaf, the key points re-read by the orchestrator, row `shipped`, stamped `663`,
  `landings/PLAN-34.md`, `plan-34-adapt-to-token-sheriff-0-9-10`. No blocker; L3-1 was already operator-accepted, L3-2 to L3-4 and the test gaps are unstaged leads
  for the operator's word. **Cleanup:** PLAN-20 and PLAN-35 re-grounded against `5b95b60b` (17 verdicts persisted by `corpus set-verdict`, producer
  `kidicap-gateway-requirements/analyze`); PLAN-35 D10 dropped, PLAN-20 deliverable 2 re-scoped, the `Skills:` declaration added to PLAN-20 (the one A3
  finding), both `## Expected Surface` sections corrected and verified by membership in `claimed[]`. No duplication, no Done-when finding, 0 blocking
  verdicts. Settled relocation done on the operator's instruction: four Decisions groups (2026-11-22, the 2026-11-23 cleanup and 0.9.10 entries, batch B,
  and the 2026-11-24 emit, landing and B2 entries) moved verbatim to `settled.md`; the live decisions (the standing fix-routing rule, batch A and C,
  the 2026-10-26 operator answers, the AS-14 re-scope) stay. **Superseded premise to not re-derive:** the 2026-11-23 note "PLAN-34 D2 must delete the
  `gatewayParClients` exclusion" did not hold: the merged runtime keeps a second `ParClient` for the step-up re-drive. **Next free ids:** ADR 0085, WARN 154.

## Plan-marshall items routed out (2026-11-24)

- 2026-11-24 — **Plan-marshall items routed out (operator: "move all plan-marshall related stuff in the corresponding inbox").** Nine
  `kind=finding` messages written with `orchestrator inbox write` (run inside /home/oliver/git/plan-marshall) to its `lessons-routing`
  inbox as sender `api-sheriff-kidicap-gateway-requirements`, sequence 018 to 026, all valid and unconsumed there: 018 `ci-verify`
  routing, 019 `source_id` stored path, 020 `post_responses` triage prose, 021 merge-lock "already free", 022 review-body count
  mismatch, 023 PLAN-33 landing-fact gaps, 024 the CI abstraction cannot read push runs on `main`, 025 the three-layer leaf's
  `grep -r` walked into `.plan/`, 026 `handle-open` usability (one item per turn, threshold persistence, `corpus verdicts` size).
  Five existing entries here were replaced by routed pointers; the PLAN-33 incomplete-landing defect stays open here with a pointer.
  **Not routed, on purpose:** the framing-corpus flake (tracked in `api-sheriff-0-3-0`), the downstream's stale link to a removed doc,
  the Sonar `architecture enrich insight` call and the executor/registry repin and `build.queue.max_slots` migrate (operator actions
  in this repository, not defects), and the Nov 19 Integration Tests reporting-step failure (dropped by the operator). The messages sit
  uncommitted in that repository's ledger worktree; this run did not touch its git state.

## Second handle-open pass of 2026-11-23 (threshold 60)

- 2026-11-23 — **Threshold lowered to 60; second `handle-open` re-read pass (operator: "revisit all finding, decide if you are 60%
  confident").** The `orchestrator.decision_confidence_threshold` knob was found at 90 (the earlier change to 75 was not on disk)
  and was set to 60 for this run only; the operator reverted it to 90 on 2026-11-24, so the knob stays 90 and nothing is owed. Decided this pass: item 5 narrowed (2 fixes to the backlog, applied at the
  threshold on the operator's wording), the WARN-id/ADR-ordinal watch retired on PLAN-20's spec, and the retry-jitter question
  answered (SmallRye's default jitter is 200 ms; 1 wording fix to the backlog). **Backlog now: 8** (5 from item 2, 2 from item 5,
  1 retry wording), under 10, so no fix plan yet; target plan still held for PLAN-34's re-ground. Items 3 and 4 were answered by
  the operator earlier in the run (measure the gate churn after PLAN-33; route the breaker-identity ADR to the next plan on
  `edge/`). **Re-read this run and still open (nothing decided on them, evidence recorded so the next run does not repeat it):**
  `Vary: Accept` absent; no `quarkus.http.access-log.*` setting; `WebSocketRelayStage.java:531` still sets the redundant
  `pongHandler` and the two near-duplicate dialer helpers still sit in `WebSocketRelayStageTest`; `token-sheriff-client-quarkus`
  still declared at `api-sheriff/pom.xml` :123-125 with no import in main; PLAN-26 L3-1 (single `revocationFailureReported`
  latch, `RpInitiatedLogout.java:121`) and the layer-2 residue (`LogoutEndpointTest.java:682` keeps its misleading name,
  `BffLogMessages.java:32` keeps a hand-written inventory, ADR-0080 does not link ADR-0071, `RpInitiatedLogout.java:58` still says
  no other path revokes); the canonical-form boot check covers `user_info`, `login`, `step_up` and the client JWKS path
  (`ReservedPathRules.java` :211, :239, :267) but not callback, logout, logout-return or back-channel-logout; no ADR records the
  pending-store fairness mechanism (`doc/adr` has none); `StepUpResultVerifier` has no caller (PLAN-20). The `getLoaderStatus`
  masking is carried by PLAN-33's spec (`plans/PLAN-33-*.md` :42-46), which is running. Not re-read, so capped at the threshold and
  not decidable: every CI-run, release-note and downstream watch, the plugin-side lessons, and the practice notes.

## TokenSheriff separation staged as WS-05 (2026-11-12)

- 2026-11-12 — **TokenSheriff separation staged as WS-05 (PLAN-33, PLAN-34) plus a TokenSheriff epic.**
  Operator asked for full separation of concerns with TokenSheriff after the 0.9.9 bump removed one
  duplicate. Decisions: (1) the work that needs only the pinned 0.9.9 is one plan, PLAN-33 (five
  deliverables: truthful JWKS status through `RetryingJwksLoader` with a failing test first, the
  library's `ErrorTextSanitizer` in `SignatureOnlyTokenVerifier`, documentation 0.9.9 made false, the
  unused `token-sheriff-client-quarkus` dependency, and a verify-first check of the refresh-versus-
  widening race); the operator named it the next plan to run. (2) Everything that needs a new
  TokenSheriff seam is NOT planned here: it is the TokenSheriff epic `api-sheriff-seams` (seven plans,
  target 0.9.10, in `/home/oliver/git/TokenSheriff`'s own ledger, not landed), and PLAN-34 deletes the
  gateway copies against the released 0.9.10, one droppable deliverable per TokenSheriff plan. The
  version bump is the release workflow's PR, never PLAN-34's. (3) Split-or-proceed: PLAN-34 carries
  seven deliverables, under the 12 cap, because each is independently droppable and a deliverable
  whose TokenSheriff plan did not ship is removed at outline rather than waited on. (4) The audit's
  "StepUpCoordinator is dead code" is rejected: PLAN-20 wires it, and PLAN-20 must also call the
  step-up result verifier. (5) Corrections the drafting made to the audit: the `pom.xml` comment on
  `GatewayExceptionMapper` was already fixed by `0c0680b3`; the race in PLAN-33 D5 involves the
  widening/step-up landing, not login (login mints a new session id). Alternative considered: one
  large plan covering both; rejected because PLAN-34 cannot start before a TokenSheriff release.

## PLAN-35 analyze, PLAN-20 re-ground, cleanup and land of 2026-11-27

- 2026-11-27 — **`analyze`, `cleanup` (settled included) and `land` (operator: "analyze, cleanup (handle settled as well) and land").** **Analyze:** PLAN-35 landed (#665, `3e530b3e`,
  merge verified through the CI abstraction) and was reconciled: one inbox landing drained (incomplete at three `unknown` keys, folded into the routed landing-gap entry), one read-only
  three-layer leaf with the key points re-read by the orchestrator, no blocker (six minor layer-3, three layer-2, three layer-1 findings, all unstaged leads), row `shipped`, stamped `665`,
  `landings/PLAN-35.md`. Ten of ten live deliverables done; the landing's 11 counts one outline-added item for the dropped D10. **Not verifiable here:** the post-merge Maven Build and Integration
  Tests on `3e530b3e` (the CI abstraction cannot read push runs on `main`, routed as message 024). Two Open Defects were retired on positive account (the PLAN-16 `Vary: Accept` half, the PLAN-22
  relay cleanups) and two gaps of the PLAN-21 residue closed. **Cleanup:** PLAN-20, the only staged spec, was re-grounded at `3e530b3e` (7 verdicts persisted, all unchanged, anchors and ordinals
  corrected, `ConfigValidator` and ADR-0085 added to its surface, verified by membership); no duplication, no Done-when finding, 0 blocking. **Settled relocation** (operator-instructed): four
  Decisions entries moved verbatim to `settled.md` (the 2026-11-25 analyze/cleanup/land, the 2026-11-24 routed-out messages, the second 2026-11-23 handle-open pass, the 2026-11-12 WS-05 staging);
  compaction ok, 34 pointers. **Next free ids at `3e530b3e`:** ADR 0086, WARN 155.

## Distribution of the open backlog over the remaining plans (2026-11-25)

- 2026-11-25 — **`cleanup`: the open backlog is distributed over the remaining plans (operator: "distribute the open aspects /
  leftover sensibly over the remaining plans").** Three owners, by surface. **PLAN-34 (running, in finalize, PR #663): nothing
  added, the running-row exclusion holds.** **PLAN-20 (staged, held): four carries, no new deliverable** (it is already at eight
  past the ~6 split guard; each is dropped at outline if refuted): the reserved-path canonical-form boot check for callback,
  logout, logout-return and back-channel-logout plus the duplicate-reserved-path rule (into D1's `ReservedPathRules` edit), the
  cookie-size re-measure (into D8, two surface entries added), the 0.2.4 default-path residual and the PLAN-33 L3-4/L3-5
  refresh-versus-widening leads plus the PLAN-23 superseded-refresh-token item (outline questions, not deliverables).
  **PLAN-35 `fix-pass-bff-edge-jwks-hygiene` (WS-01, NEW, staged): the DUE FIX PLAN, eleven deliverables**, under the operator's
  12-deliverable authorisation (memory `plan-size-12-deliverables`: aggregate into few large plans; this overrides the ~6 guard,
  and the rationale is recorded here as the guard asks). Map: D1 `Vary: Accept`; D2 WebSocket relay cleanups; D3 per-reason
  `ApiSheriff-147` WARN plus the cookie-mode replay decision; D4 PLAN-26 layer-2 pass plus `destroyIfCurrent` test; D5
  pending-store fairness ADR plus eviction signal; D6 retry-gap wording (operator picks soften or `.jitter(0)` at outline); D7
  PLAN-28 config leftovers; D8 the five held `RetryingJwksLoader` fixes; D9 PLAN-33 JWKS findings L3-1..L3-3; D10 logout-verifier
  WARN reason (PLAN-33 L2-1); D11 hygiene sweep (`@since`, doc lag, raw-value echo), run last. **Sequencing: PLAN-35 is emitted
  after PLAN-34 merges** (D7 to D10 are written against files PLAN-34 rewrites and are dropped, not re-implemented, where it
  deleted the code), and after PLAN-20 unless the `next` gate reads the overlap as acceptable (shared: `BffLogMessages`,
  `SessionBinding`, `doc/LogMessages.adoc`, `doc/security-threat-model.adoc`, `doc/user/bff-session.adoc`). **Left open as
  decisions, owned by no plan** (the operator's answers did not decide them): the access log, the PLAN-23 scope-fallback item,
  the login-initiation rate limiter, `authorize` before the store, the TokenSheriff separation audit's TS-first remainder, the
  Sonar `architecture enrich insight` call, the PLAN-26 wall-clock figure, the PLAN-18 red run. **Staging acts were the
  operator's wording and are recorded as such; the specs are staged, nothing is emitted.** Claims in PLAN-35 that were not
  re-read this run are labelled HYPOTHESIS with their last-read date; three were re-read at `b236bf06` (`pongHandler`
  :531, the single `revocationFailureReported` latch, the "100 ms apart" wording). **Cleanup A1 re-ground of PLAN-20 stays
  DEFERRED** until PLAN-34 merges (it shares 36 files and rewrites the claimed surface; PLAN-34 itself is `running` and excluded).
  **Phase B relocation judgement deferred** (no settled-versus-live confirmation asked this pass; a deferred relocation is safe).
