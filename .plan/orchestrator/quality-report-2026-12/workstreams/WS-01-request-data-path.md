# WS-01: Request data path

epic: quality-report-2026-12

> Charter document for one workstream. Tracked in the `workstreams[]` field of the epic header.

## Charter

The path a request takes from the listener to the upstream and back: admission, relay, egress clients, route dispatch, static assets and the forward policy. Closed when no client behaviour can take a relay cap, an upstream or the listener away from other clients, a truncated upstream answer never looks complete, and the path the gateway authorises is the path it forwards.

## Scope

- In scope: edge/, asset/, forward/, routing/, pipeline/ path handling, detection/
- Out of scope: configuration loading and validation (WS-02), TLS and authentication (WS-03)

## Plans

| Plan | Status | Notes |
|------|--------|-------|
| PLAN-01-edge-relay-upstream-availability | running | Edge, relay and upstream availability — 34 findings |
| PLAN-02-routing-assets-forwarding | staged | Routing, static assets and forward policy — 15 findings |
| PLAN-09-adopt-cui-http-3-4-path-contract | staged | Adopt the cui-http 3.4 canonical-path contract — 8 findings; after PLAN-10, PLAN-01 and PLAN-02 |
| PLAN-10-cui-http-3-4-upgrade | shipped | Landed as #758 (`89ab86e5`, 2026-12-28): the cui-http 3.4 upgrade and its path-parameter rule — 3 findings |

## Sequencing and Surface Notes

- PLAN-01 and PLAN-02 both touch `edge/terminal/` and `edge/relay/`; expect an overlap question and prefer PLAN-01 first. PLAN-09 rewrites the dispatch and asset path handling and runs after both.
- PLAN-10 has landed; the dependency of the other nine plans on it is met.
