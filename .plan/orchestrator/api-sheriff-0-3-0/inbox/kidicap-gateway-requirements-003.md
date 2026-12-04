envelope_version=1
sender_type=orchestrator
sender_id=kidicap-gateway-requirements
epic=api-sheriff-0-3-0
kind=finding
created=2026-12-04T08:45:15Z

## Transfer 3 of 3: operator actions, downstream obligations, watches and practices from kidicap-gateway-requirements (closing)

### Operator actions still open

- Relay to the downstream (kidicap-gateway) that AS-14's upstream-signalled step-up shipped with a BODYLESS-ONLY replay: GET and HEAD without a positive declared length are replayed; a body-bearing request, OPTIONS and DELETE take the browser step-up. Narrower than downstream message `-009`. Not sent.
- Repin the plugin registry (`python3 marketplace/targets/claude/registry_pin.py --apply`, in the plan-marshall meta-repository). Read 2026-12-04: registry pins 0.1.2184 / 0.1.2228, executor 0.1.2210.
- `build.queue.max_slots` migration (`manage-build-server config migrate`): recorded as owed, not re-checked.
- Optional: delete by hand the internal-triage reply once posted publicly on PR #346.

### Downstream obligations

- kidicap-gateway still links to the removed `doc/api-sheriff-aenderungen.adoc` (about 30 references, `#as-N` anchors). Downstream's to repoint.
- Tests the downstream cites as evidence, do not remove or rename unnoticed: `BffReservedPathPrecedenceIT`, `BffRefreshSingleFlightIT`, `BffRefreshScopeWireIT` (including `refreshGrantsCarryTheSessionScopeOnTheWire`), `BffRefreshTransientFailureIT`, `BffTlsRelaxationIT`, `HtmlErrorPageIT`, `BffSessionAbsoluteTtlIT`, `BffSessionInstanceIsolationIT`, `BffPendingLoginBoundIT`, `BffUnboundTokenResponseIT`, `BffSessionScopeParityIT.navigationNeedingARefusedScopeIsRefusedAtThePush` and `.xhrNeedingARefusedScopeIsRefusedAndTheSessionSurvives`.
- Downstream 0.2.4 residual: `oidc.client_authentication.jwks_path` defaults to `/bff/jwks`, outside a build-time context path (now documented in `doc/user/context-path.adoc`); Keycloak adds a `302` to `login-actions` after a pushed request.

### Open ledger watches

- PLAN-26 lane `total_wall_seconds` of about 28 hours does not reconcile with the session clock. Closes when explained.
- Landing-fact gaps recur: PLAN-36's landing misses `review_body_findings_total`, `review_body_findings_handled`, `sonar_open_new_issues` (and the gate measurement and Playwright result its spec asked for). Earlier cases were routed to plan-marshall (`lessons-routing`, message `-023`); PLAN-36's is not routed.

### Standing practices measured in this epic (carry if useful)

- A validator that guards a runtime behaviour reuses the runtime's own normalisation, with a parity test over EVERY runtime reader (violated again by defect 1 in transfer 1).
- Search `doc/**` for a config key before declaring a plan's doc set; sweep a wording fix across every sibling document in the same act.
- Treat prose describing behaviour as an assertion to verify against code.
- A semantics change of a config key also sweeps the compose overlays, test comments, line citations in `doc/development/**`; verify each hit.
- Declared plan surfaces understate footprints about threefold; treat a `disjoint` verdict as weak evidence.
- Two plans that both add integration suites collide on the native integration job's wall-clock.
- Test practice: await metrics and logs written in Vert.x end handlers; mirror a new `gateway.yaml` block into the passthrough-empty benchmark overlay; make generated bind-mounted files world-readable; use the `HTTPBIN_ROOT` upstream for specific origin statuses; assert `Cache-Control` by directive.
- Budget for new-code Sonar findings on test-heavy changes. CodeRabbit refuses pull requests over 100 files: split before opening.
