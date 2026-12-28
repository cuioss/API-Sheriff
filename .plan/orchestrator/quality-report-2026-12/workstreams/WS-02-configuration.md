# WS-02: Configuration fail-closed

epic: quality-report-2026-12

> Charter document for one workstream. Tracked in the `workstreams[]` field of the epic header.

## Charter

The configuration surface: loading, environment substitution, the validation rules and the request-time enforcement of declared limits. Closed when every accepted key either acts or is refused at boot.

## Scope

- In scope: config/load, config/validation, config/topology, the security_filter limits wherever they are enforced
- Out of scope: path canonicalisation (WS-01 PLAN-09 and PLAN-10), token validation keys (epic api-sheriff-tokensheriff-dedup)

## Plans

| Plan | Status | Notes |
|------|--------|-------|
| PLAN-03-configuration-fail-closed | staged | Configuration loading and validation fail closed — 38 findings |

## Sequencing and Surface Notes

- PLAN-03 enforces security_filter limits inside `edge/assembly` and `pipeline/`; that is one or two files shared with PLAN-01/PLAN-02.
