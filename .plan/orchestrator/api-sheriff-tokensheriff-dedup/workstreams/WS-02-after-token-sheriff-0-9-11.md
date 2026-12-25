# WS-02: After Token Sheriff 0.9.11

epic: api-sheriff-tokensheriff-dedup

> Charter document for one workstream. Lives at `workstreams/WS-02-after-token-sheriff-0-9-11.md` and
> is tracked in the `workstreams[]` field of the epic header, `status.json`. See
> `persona-plan-orchestrator/standards/orchestration-model.md` for the tier contract.

## Charter

Pin Token Sheriff 0.9.11 and replace the gateway copies whose library replacement ships in it: the JWKS
wrapper and readiness view, the challenge lexer, the PEM parser and P-256 check, the publishable JWK, and
the log escaper. Gated: the rows stay `parked` until 0.9.11 is on Maven Central, and both specs are
re-grounded against the released API before they are unparked.

## Scope

- In scope: root `pom.xml` token-sheriff version; `auth/` JWKS loader and key-set status;
  `quarkus/GatewayReadinessCheck`; `bff/challenge/UpstreamChallenge`; `bff/reserved/StepUpEndpoint`,
  `ClientJwksEndpoint`; `bff/client/ClientSigningKey`; `config/validation/rule/RuleSupport`;
  `ConfigValidationCommand`; their tests, ADRs and docs.
- Out of scope: step-up and refresh/logout helpers routed to Token Sheriff's `client-framework-aspects`
  (epic Watches).

## Plans

| Plan | Status | Notes |
|------|--------|-------|
| PLAN-03-pin-0-9-11-and-adopt-library-jwks-lifecycle | parked | owns the version bump |
| PLAN-04-adopt-challenge-key-material-and-sanitiser-seams | parked | depends on PLAN-03 |
| PLAN-05-adopt-token-sheriff-session | parked | depends on PLAN-03; moves the BFF session layer onto the library; carries 15 quality-review findings as acceptance checks; runs last |

## Sequencing and Surface Notes

- Token Sheriff side: `client-framework-aspects` PLAN-17 (JWKS) feeds PLAN-03; its PLAN-18 and PLAN-19 feed
  PLAN-04 (transferred 2026-12-07 from `consumer-seams-0-9-11` PLAN-01..03). A library plan that ships modified changes these specs — re-ground before unparking.
