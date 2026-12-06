# WS-01: Adopt now (no library release needed)

epic: api-sheriff-tokensheriff-dedup

> Charter document for one workstream. Lives at `workstreams/WS-01-adopt-now.md` and is tracked in
> the `workstreams[]` field of the epic header, `status.json`. See
> `persona-plan-orchestrator/standards/orchestration-model.md` for the tier contract.

## Charter

Delete the gateway copies that token-sheriff 0.9.10 already replaces, and remove the small duplication that
is internal to the gateway. Closes when the back-channel logout path runs on the library validator and the
local duplicates named in PLAN-02 are gone.

## Scope

- In scope: `bff/logout/` (validator, replay guard, verified-token record, receiver), its producer wiring,
  `auth/AuthenticationStage` insufficient-scope challenge, the two trust-profile resolvers,
  `bff/reserved/CallbackEndpoint.activeScopes`, their tests and docs.
- Out of scope: anything needing Token Sheriff 0.9.11 (WS-02).

## Plans

| Plan | Status | Notes |
|------|--------|-------|
| PLAN-01-adopt-library-logout-token-validator | staged | operator decision 2026-12-06 |
| PLAN-02-local-dedup-hygiene | staged | trust resolvers, challenge builder, scope read |

## Sequencing and Surface Notes

- PLAN-01 and PLAN-02 share no source file; both may append to `doc/LogMessages.adoc` only if a message
  changes.
