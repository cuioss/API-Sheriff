# History: kidicap-gateway-requirements

## Close — 2026-12-04

Closed on operator instruction ("close and archive and land then").

### Vision as pursued

The KIDICAP Gateway (a downstream deployment built on API Sheriff 0.2.1) catalogued fourteen changes
it needs from API Sheriff beyond 0.2.1 — numbered AS-1 to AS-14 in its requirements document
(`doc/api-sheriff-aenderungen.adoc`, German; archived verbatim in this tree under `archive/`, see
`references.json`). They span two blocking defects (AS-7 structured userinfo claims, AS-13 query
validation after decoding), new routing/portal features (application catalog and portal page, HTML
error pages, redirect action with exact-path routes, optional `base_url`), session and OIDC
behaviour (session check without token relay, login return URL with query, per-endpoint scopes with
scope step-up), header handling (`security_headers` per anchor, CSP, precedence mode), and smaller
fixes (`upstream.path` semantics, JWKS readiness, `Location` rewrite, asset index/fallback). This
is far too large for one plan: the items touch disjoint subsystems (config schema, routing, BFF/OIDC,
security filter, asset serving, health) and several depend on each other (AS-2 needs AS-1's
template; AS-6's default return URL targets AS-1's `portal.path`; AS-1 migration uses AS-3).

API Sheriff is pre-1.0: every change is introduced directly — no aliases, warnings, shims or
transition phases. All epic artifacts are written in English. The epic is **done** when every AS
item has either shipped in API Sheriff (merged PR, documented, native-image covered where the item
asks for it) or been explicitly rejected / deferred with a recorded decision, so the gateway can
migrate on the next parent-version bump. Staged second-stage items (AS-1 per-user visibility and
circuit-breaker state; AS-14 per-endpoint token narrowing) are out of scope unless promoted by a
decision.

### Final START HERE (rendered by `resume-summary` before the close)

**Resume anchor**: === 2026-12-04 (cleanup, ready to close): every plan is terminal and archived, the queue and own inbox are empty, the charter (AS-1..AS-14, downstream messages 001-013) is complete. All open aspects were moved to the api-sheriff-0-3-0 inbox (kidicap-gateway-requirements-001..003.md); nothing is owned here any more. The ad hoc S4449 suppression merged as #685 (860ac1e4) and Dependabot #679 as 70724525. NEXT: land the ledger, then /plan-orchestrator close and archive on the operator word (not run). ===
**Phase**: orchestrating
**Inbox (derived)**: 0 queued, 166 archived
**Archived**: 24 rows in queue/archive/, 24 files in plans/archive/ and 5 charters in workstreams/archive/
**Queue** (staged, in order):
- (empty)

### Final Ordered Queue

| # | Plan | Workstream | Status | Surface (expected) | Lane |
|---|------|------------|--------|--------------------|------|
| — | (empty) | — | — | — | — |

### Queue outcome (from `queue/archive/`, 24 rows; the live queue is empty)

| Plan | Outcome | Slug | PR | Workstream |
|------|---------|------|----|------------|
| PLAN-13 | shipped | defect-fixes | #334 | WS-01 |
| PLAN-14 | shipped | session-and-scopes | #337 | WS-04 |
| PLAN-15 | shipped | routing-and-headers | #320 | WS-02 |
| PLAN-16 | shipped | application-portal | #343 | WS-03 |
| PLAN-17 | shipped | jwks-egress-allowlist | #345 | WS-01 |
| PLAN-18 | shipped | route-header-matcher-defects | #346 | WS-02 |
| PLAN-19 | shipped | session-fallback-on-bearer | #356 | WS-04 |
| PLAN-20 | shipped | upstream-signalled-step-up | #676 | WS-04 |
| PLAN-21 | superseded | login-flood-pending-records | — | WS-04 |
| PLAN-22 | shipped | websocket-early-frame-race | #350 | WS-02 |
| PLAN-23 | shipped | session-route-scope-parity | #369 | WS-04 |
| PLAN-24 | shipped | jwks-unknown-kid-refresh | #430 | WS-01 |
| PLAN-25 | shipped | integration-test-evidence | #408 | WS-02 |
| PLAN-26 | shipped | logout-truth-up | #592 | WS-04 |
| PLAN-27 | shipped | integration-test-evidence-follow-ups | #433 | WS-02 |
| PLAN-28 | shipped | jwks-refresh-follow-ups | #437 | WS-01 |
| PLAN-29 | shipped | upstream-inert-keys | #586 | WS-02 |
| PLAN-30 | shipped | early-answer-upstream-port-exhaustion | #448 | WS-02 |
| PLAN-31 | shipped | jwks-exact-publish-rule | #605 | WS-01 |
| PLAN-32 | shipped | early-answer-it-timeouts | #466 | WS-02 |
| PLAN-33 | shipped | adapt-to-token-sheriff-0-9-9 | #656 | WS-05 |
| PLAN-34 | shipped | adapt-to-token-sheriff-0-9-10 | #663 | WS-05 |
| PLAN-35 | shipped | fix-pass-bff-edge-jwks-hygiene | #665 | WS-01 |
| PLAN-36 | shipped | closing-fix-and-cleanup-pass | #683, #684 | WS-04 |

23 shipped, 1 closed unshipped (PLAN-21, superseded), 0 parked. The earlier specs PLAN-01..PLAN-12
sit in `plans/superseded/` without queue rows (superseded at aggregation, 2026-09-15).

### Decision record

`epic.md` § Decisions, with the older blocks in `settled.md`. Per landing: `landings/`.

### Unresolved defects and watches, carried forward as leads

Moved to the `api-sheriff-0-3-0` epic inbox on 2026-12-04, unprocessed there at close time:

- `kidicap-gateway-requirements-001.md` — defects and fix backlog. First two, both fail-closed, no plan:
  a `forwarded.trusted_proxies` entry with a space beside the `/` passes validation and then breaks
  assembly; a `max_age=0` step-up is nearly always refused.
- `kidicap-gateway-requirements-002.md` — unverified leads, security and verification items (main-branch
  runs unread, critical Dependabot alert unverified, no security review of PLAN-36), accepted limits.
- `kidicap-gateway-requirements-003.md` — operator actions (downstream message on the bodyless-only
  replay, registry repin), downstream obligations, watches, practices.

### Closing rationale

The charter (AS-1..AS-14, downstream messages 001-013) is complete; AS-14 shipped with a bodyless-only
replay, narrower than downstream message `-009`, and the downstream has not yet been told. Every plan is
terminal and archived. What remains is residue of the shipped work, and it now belongs to the successor
epic. `close` ran with the restart check's `registry_parity` signal not ready (an operator action).
