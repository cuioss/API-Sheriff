envelope_version=1
sender_type=orchestrator
sender_id=kidicap-gateway-requirements
epic=api-sheriff-0-3-0
kind=finding
created=2026-12-04T08:45:15Z
revision=1
amended=2026-12-04T10:24:33Z

## Transfer 1 of 3: open defects and fix backlog from kidicap-gateway-requirements (closing)

Operator instruction 2026-12-04: "Cleanup the orchestrator, prepare to close / archive. Move all open aspects / tasks to api-sheriff-0-3-0 inbox." Nothing below has a staged plan. Line numbers read at `13ab3cbb`. Full record: `landings/PLAN-36.md` and `epic.md` of the kidicap-gateway-requirements tree (under `archived-orchestrators/` once archived).

### Defects (read from merged code and library bytecode, nothing run)

1. **MAJOR, fail-closed: a spaced `forwarded.trusted_proxies` entry breaks the boot.** `"192.0.2.0 /24"` or `"192.0.2.0/ 24"` passes boot validation (`TcpPeerGate.Cidr.parse` strips both halves) and the offline check. cui-http 3.2 `CidrRange.parse` strips only the whole entry and throws `IllegalArgumentException` at `ForwardedTrust.of` (`ForwardedTrust` :87-92; `GatewayEdgeRoute` :441, `BffRuntimeProducer` :957). `EdgeRulesTest` :536-541 pins these entries as bootable. Introduced by PLAN-36 (#683); before, they were refused with a located message. A fix needs a parity test that drives BOTH runtime readers.
2. **MAJOR, fail-closed, needs an operator decision: a `max_age=0` step-up is nearly always refused.** `BffRuntimeProducer` :761 builds `StepUpResultVerifier(clock, Duration.ZERO)`; token-sheriff-client 0.9.10 refuses when whole-second `now - auth_time` exceeds `max_age`. `max_age=0` passes only when authentication and verification share a second; an identity-provider clock behind the gateway refuses small values. No callback test at the boundary. Choose: small allowed skew, or document the limit.
3. **Minor:** `ConfigProducer` :64-66 Javadoc names `renderForMessage`, the code uses `renderForLog`. `TopologyResolver` :256-280 formats the topology alias unbounded in three refusals.
4. **`java:S4449` false positive in `ConfigProducer`: MERGED 2026-12-04**, #685 (`860ac1e4`), a `@SuppressWarnings` with rationale on `buildOnce()`. Only owed: confirm the SonarCloud analysis of `main` shows the finding gone (the PR analysis reported no open issues; `main` was not re-read).

### Test and documentation residue

- The replayed upstream response's release is unpinned (`TerminalDispatch` :369-376; no test goes red if the inner `relayedOrReleased` is removed).
- A late HTTP/2 body byte "does not end the replay" is documented but unpinned (`GatewayEdgeRouteUpstreamStepUpTest` :467-500).
- Back-channel logout: the 5 s per-call hold is recorded; no bound on concurrently held requests is.
- ADR-0080 has no link to ADR-0071. `doc/architecture/terminal-actions-and-protocols.adoc` :36 still says a plain "100 ms delay".
- The only recorded Playwright run (2026-12-02, `doc/development/bff-cookie.adoc` :341) predates both PLAN-36 merges.
- Access-log boot parity resolves projected keys by hand (fails closed on a new key). `management.tls.enabled` ignores a placeholder value (fails safe). `TcpPeerGate.Cidr` repeats its prefix check.
- Not verified: whether the old PLAN-33 wording lag in `doc/user/bff-session.adoc` / `doc/variants/02-bff-session.adoc` and the unswept old BFF comments were closed by PLAN-36.
- Cookie-size byte figures in the two cookie-BFF documents are not reproducible from a retained build log.
