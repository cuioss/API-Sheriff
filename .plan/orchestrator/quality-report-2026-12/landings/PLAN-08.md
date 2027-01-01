# Landing Analysis: PLAN-08 — Documentation, threat model and ADR corpus

epic: quality-report-2026-12
workstream: WS-05
pr: #767 (`810d1444`, 89 files) and #768 (`84e18646`, 20 files), both merged through the merge queue

> Landing record for one shipped plan, written by the `analyze` verb on 2027-01-01 after checking the inbox
> message `rb-08-documentation-threat-model-adr-001.md` against the merged tree at `748f7a59`, the pull requests and CI.

## Deliverable Fidelity vs Spec

| Deliverable (spec) | Verdict | Evidence |
|--------------------|---------|----------|
| 1. Threat model, FAPI status | shipped-as-specified | new entries `gw-07-slow-upstream`, `gw-17`, `gw-18`, `gw-19`; `doc/fapi_status.adoc` |
| 2. Configuration reference, architecture, diagrams | shipped-as-specified, one stale diagram text | L3-3 |
| 3. User guides | shipped-modified | new `doc/user/operations.adoc`, one untrue sentence (L3-2). The validator rules of QR-061 are deferred (disclosed) |
| 4. ADR corpus | shipped-as-specified | QR-021 documented in ADR-0076, `edge-security.adoc:474-480` and GW-16, which its recommendation allows |
| 5. Agent and contributor files | shipped-as-specified | QR-196 and QR-197 refuted |
| 6. Residue of the PLAN-05 landing | shipped-as-specified | the search for the old wording finds nothing further |

## Three-Layer Analysis

Read by one read-only agent: by reading, no build, no test run, no write. The orchestrator re-read L1-2, L2-1 and all
rows of layer 3 at the file and line given, and added `doc/LogMessages.adoc:126` to L3-2. L1-1, L2-2, L2-3 and the
"sound" list are recorded from the agent's reading and not re-read.

- **Dispatch:** one read-only leaf — reason: 108 files of documentation to compare with the code they describe
- **Verdict:** layer 1 findings (2 minor, 1 info); layer 2 findings (1 minor, 2 info); layer 3 findings (1 major that predates the plan, 2 minor, 3 info). No blocker.

### Layer 1 — Specified

| Finding | Claim | Verdict | Polarity | Evidence (file:line) |
|---------|-------|---------|----------|----------------------|
| L1-1 (minor) | Every deliverable asks for a regression test per fix in a plan that changes documents only | checked | refutes | spec § Deliverables |
| L1-2 (minor) | The Expected Surface names two ADR files, deliverable 4 targets the corpus | checked | refutes | spec § Expected Surface |
| L1-3 (info) | "Each finding still reproduces" failed for QR-196, QR-197 and parts of QR-071, 131, 200, 201, 205, 246 | checked | refutes | landing message § Hypotheses |

**Layer 1 verdict:** findings — 3

### Layer 2 — Implemented

Every change that is not AsciiDoc or SVG is a comment or Javadoc, so "no behaviour changed" holds. No file is unexplained.

- L2-1 (minor): the code residue is handed to "epic `quality-report-2026-12`" without a plan. Routed below.
- L2-2 (info, lane misstatement): QR-201 is called not reproducible for GW-07 because "the cited tests exist"; the main entry of GW-07 cites none. The verdict holds for another reason (GW-07 is PARTIAL).
- L2-3 (info): "0 new errors" of the AsciiDoc validator; the root `README.adoc` keeps two old ones (disclosed).

**Layer 2 verdict:** findings — 3

### Layer 3 — Correct

| Defect | File:line | Triggering input | Effect | Severity |
|--------|-----------|------------------|--------|----------|
| L3-1 | `pipeline/PipelineRequest.java:452-455`, `edge/relay/ResponseStage.java:306-320` | an upstream on a session route sends `CDN-Cache-Control`, `Surrogate-Control` or `Edge-Control` with a lifetime, and the gateway adds a cookie to that response | The gateway sets `Cache-Control: no-store` and relays the other field. A cache in front that follows it and stores `Set-Cookie` hands one caller's session cookie to another. Predates the plan, which documented it (GW-17). Such a cache breaks the documented deployment requirement. The filter exists (`http/StorageDirectiveHeaders.defeatsNoStore`) and is used on assets and failed relays only | major, conditional |
| L3-2 | `doc/user/operations.adoc:25-30` (new), `doc/LogMessages.adoc:126` (older) | `token_validation` missing | Both say every refusal of a configuration arrives as `ApiSheriff-200`, then `ApiSheriff-201`. `TokenValidatorProducer.java:195-200` refuses with a plain `GatewayException`, as the JWKS checks beside it do; an alert on 200 and 201 misses them | minor, false claim |
| L3-3 | `doc/resources/diagrams/asset-and-redirect-actions.svg:11` | — | "5 s connect / 10 s read": since #764 and #769 the 10 s bound the whole exchange | minor, false claim |
| L3-4 | `quarkus/GatewayReadinessCheck.java:81-82` | — | The Javadoc says a gateway without `token_validation` reports `not-applicable`; such a gateway does not start | info, false claim |
| L3-5 | `doc/architecture/observability-and-errors.adoc:114,165` | — | The `405` and `502` rows do not name the asset cases of #764; omissions | info |
| L3-6 | `edge/end/InboundStreamWindow.java:170` | — | Names Vert.x 4.5; whether 5.x behaves the same is not shown by reading | info |

Read and found sound: the comparison of #767 with #764 (GW-05, GW-17, relay cut-off, ADR-0020) found no other refuted
statement; `operations.adoc` on the drain, log identifiers and metric names; ADR-0010, 0020, 0033.

**Layer 3 not shown by reading:** the Vert.x 5.2.3 class names and the management limits of Quarkus 4.0.2.1 (jar facts
the lane read with `javap`); that an `oidc.issuer` outside the issuers fails each login with `400`.

**Layer 3 verdict:** findings — 6

### Conformance to the Project's Own Rules

| Rule source | Rule | Verdict | Evidence |
|-------------|------|---------|----------|
| AGENTS.md § Git Workflow | a second pull request only beyond 100 files | conforms | 89 + 20 files |
| `doc/development/adr-writing.adoc` | no own issue number, pull request or date in a record | conforms | the numbers left in ADR-0003, 0063, 0074, 0082 belong to other projects, so the lane's residue on them is void |
| spec | quality gate, `verify`, Sonar zero | not_shown_by_reading | see Routing below |

## Minors kept here (no deliverable)

| Finding | Severity | File:line |
|---------|----------|-----------|
| L3-5, L3-6 | info | see above |
| Lane residue: `EventType.AUTH_WEAKENED` declared, never emitted | info | `events/EventType.java:54` |
| Lane residue: no 512 KiB bound (ADR-0010 says so) | info | `config/NeutralPolicyConfigSource.java:364-369` |
| Lane residue: no `ulimits.nofile` in the compose files, no `client_header_timeout` in the sample nginx (both documented) | minor | `doc/user/compose-sample.adoc:783-792` |
| Lane residue: three packages without `@NullMarked` | info | ADR-0033 |
| Lane residue: imprecise comments | info | `config/ConfigLogMessages.java:494`, `OidcSessionRules.java:380-381`, `GatewayEdgeRouteBffWiringTest.java:156` |

## Metrics and Anomalies

- Tokens: `unknown` (the one missing required fact of the message).
- Anomalies: each gate run rewrote 138 foreign files; #768 waited for #764 at the request of that session.

## Routing and Merge Behavior

- Review: re-read with `review-gate` after 2027-01-01T21:36Z: unresolved threads 0 and 0; body findings 10 and 0. The
  message says 11 by its own count and discloses the difference. Handled: **not re-verified**. On thread
  `PRRT_kwDOPatrT87KP4jv` of #768 (`application.properties:236`, minor) the lane declined with a reason and the
  reviewer did not mark it as addressed.
- CI/merge: `810d1444` and `84e18646` green on `main`, snapshot deployment included.
- Halt-answer provenance: none.
- Sonar: the message says 0 and 0. The re-read answers `undecidable` (`head_revision_unavailable`) for both; the
  analyses it names are of the final heads `9f67f8fb` and `9085a667`. Recorded as unknown at re-read.

## Reconciliation Actions

- [x] row `status` → `shipped`
- [x] row `pr` stamped — 767
- [x] row `landing` stamped — `landings/PLAN-08.md`
- [x] row `plan_marshall_plan_id` stamped — `08-documentation-threat-model-adr`
- [x] epic.md narrative reconciled
- [x] resume anchor updated, `queue-view.md` regenerated

## Follow-Ups

Routing under the plan profile `consolidating`:

- L3-1 (major) and L3-3 (false claim): PLAN-09 deliverable 4. It works on the same request and asset classes.
- L3-2, L3-4 (false claims) and the validator rules of QR-061: PLAN-03 deliverable 6, the plan of the boot rules.
- QR-021: closed by documentation, as its recommendation allows; whether the code should change as well is an operator
  question of this epic (handle-open).
- The ADR-0002 citation in the epic `api-sheriff-0-3-0` (QR-132): that epic's tree is not written from here; named to
  the operator.
