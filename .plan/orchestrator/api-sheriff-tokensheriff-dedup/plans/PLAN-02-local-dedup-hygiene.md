# PLAN-02: Local dedup hygiene

epic: api-sheriff-tokensheriff-dedup
workstream: WS-01

> Staged plan spec — one shippable unit of work, ready for `/plan-marshall` hand-off.
> This spec is SELF-SUFFICIENT: the emitted command is a one-line pointer and carries no
> brief, so every per-plan carry is authored here and nowhere else.
> See `persona-plan-orchestrator/standards/orchestration-model.md` for the tier and
> hand-off contract.

## Objective

Remove three small duplicates that need no new Token Sheriff release: the trust-profile resolution sequence
written twice inside the gateway, the hand-built `insufficient_scope` challenge that token-sheriff 0.9.10's
`BearerChallenge` builder already produces, and the hand-parsed access-token `scope` claim whose stated
reason (the library accessor throwing) no longer holds.

## Deliverables

1. **One trust-profile resolution path.** `auth/JwksTrustProfileResolver` and
   `tls/EgressTrustProfileResolver` both look a logical profile name up in the TLS registry, refuse a
   trust-all profile, refuse a profile with no trust material, and wrap a load failure. Keep that sequence
   once and have both call it; every refusal message, its key naming and its exception type stay as they
   are.
   - Skills: pm-dev-java:java-core, pm-dev-java:java-quarkus
   - Persona: implementer
2. **Library challenge builder with a boot-time bound.** Build the `insufficient_scope` header in
   `auth/AuthenticationStage` with `BearerChallenge.insufficientScope().scopes(..).build()`. The builder
   throws above `BearerChallenge.MAX_SCOPE_TOKENS` (64) scopes; the schema already restricts each scope to
   the RFC 6749 scope-token grammar, so the only remaining gap is the count. Refuse at boot a bearer route
   whose required scope set (`oidc.scopes` ∪ `endpoint.scopes`) exceeds 64 entries, through a
   `ValidationRule` in the existing auth rules, so the runtime build can never throw.
   - Skills: pm-dev-java:java-core, pm-dev-java:java-security
   - Persona: implementer
3. **Library scope accessor.** In `bff/reserved/CallbackEndpoint.activeScopes`, read the granted scopes
   through `AccessTokenContent#getScopes()` (it returns an empty list for an absent claim in 0.9.10) and keep
   the fallback to the requested scopes when the result is empty. Remove the stale Javadoc sentence.
   - Skills: pm-dev-java:java-core
   - Persona: implementer
4. **Tests and docs.** Byte-identical challenge output for a route with 1, 2 and 64 scopes; boot refusal at
   65; every trust-profile refusal reached from both resolvers; a callback with a space-separated `scope`
   string, a list-typed claim and no claim. Configuration docs name the new boot refusal.
   - Skills: pm-dev-java:junit-core, pm-dev-java-cui:cui-testing, pm-documents:ref-asciidoc
   - Persona: module-tester

**Done when:**

- A gateway configuration whose bearer route requires 65 scopes is refused at boot; the test fails at
  `4c7507cb` and passes after.
- The `WWW-Authenticate` bytes for 1, 2 and 64 missing scopes are identical before and after — holds at
  `4c7507cb` and after.
- Every existing `JwksTrustProfileResolverTest` and egress trust-profile test holds at `4c7507cb` and
  after, unchanged.
- `verify -Ppre-commit` and `verify` are green, and the tree carries no unattributed gate churn.
- The pull request's open Sonar read at the head lists zero new-code issues and zero hotspots left to
  review, with the rules left open named. A failed read is recorded as `unknown`, never as `0`.

## Standing Constraints

- Operator-visible refusal texts of the trust-profile resolvers do not change.
- Build through the executor; no new dependency; token-sheriff stays at 0.9.10.
- Sonar: fix by default; in-code suppression only with a rationale; a dismissal only on the operator's
  selection, recorded as `operator-selected: {issue-key}: {reason}`.

## Claim Labels

- OBSERVED: `AuthenticationStage` composes the challenge by hand and justifies it by the builder throwing on more than 64 scopes or a non-scope-token name — read at `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/auth/AuthenticationStage.java` § `insufficientScope` (lines 218-237).
- OBSERVED: both schemas pin every scope entry to `^[\x21\x23-\x5B\x5D-\x7E]+` — read at `api-sheriff/src/main/resources/schema/gateway.schema.json` § `/properties/oidc/properties/scopes/items/pattern` and `endpoint.schema.json` § `/properties/endpoint/properties/scopes/items/pattern`.
- OBSERVED: `AccessTokenContent.getScopes()` returns `List.of()` for an absent claim in 0.9.10 — read at TokenSheriff `token-sheriff-validation/src/main/java/de/cuioss/sheriff/token/validation/domain/token/AccessTokenContent.java` § `getScopes` (line 102).
- OBSERVED: `CallbackEndpoint.activeScopes` justifies its hand-parse by that accessor throwing — read at `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/reserved/CallbackEndpoint.java` § `activeScopes` Javadoc (lines ~722-731).
- HYPOTHESIS: `getScopes()` yields the same set as the hand-parse for a space-separated string claim (the library's scope mapper splits on whitespace) — confirm/refute at TokenSheriff `token-sheriff-validation/src/main/java/de/cuioss/sheriff/token/validation/domain/claim/mapper/ScopeMapper.java` § `map` (verify-at-outline).
- HYPOTHESIS: the two trust-profile resolvers repeat the same lookup / trust-all / no-material / load-failure sequence — confirm/refute at `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/auth/JwksTrustProfileResolver.java` § `resolveProfile` and `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/tls/EgressTrustProfileResolver.java` § `resolve` (verify-at-outline).
- HYPOTHESIS: no existing rule bounds the size of a route's required scope set — confirm/refute at `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/AuthRules.java` (verify-at-outline).

## Expected Surface

- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/auth/JwksTrustProfileResolver.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/tls/EgressTrustProfileResolver.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/auth/AuthenticationStage.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/AuthRules.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/reserved/CallbackEndpoint.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/auth/JwksTrustProfileResolverTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/auth/AuthenticationStageTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/tls/`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/config/validation/rule/`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/bff/reserved/CallbackEndpointTest.java`
- OBSERVED: `doc/configuration/authentication-and-oidc.adoc` [append]

## Dependencies and Sequencing

- Depends on: none
- Overlaps with: PLAN-01 on `CallbackEndpointTest.java` (PLAN-01 rewires its receiver fixture, this plan
  adds scope cases) and on `doc/configuration/authentication-and-oidc.adoc` — one rewrite/rewrite file plus
  one append; below the two-file prompt threshold, so they may run together, but expect a trivial merge.
- Adjacent to: PLAN-04's `RuleSupport` rewrite (same `config/validation/rule/` package, different file).

## Hand-Off Command

```text
/plan-marshall task="implement .plan/orchestrator/api-sheriff-tokensheriff-dedup/plans/PLAN-02-local-dedup-hygiene.md"
```

## Write-Boundary

The plan implementing this spec touches only its own repository source and tests. It creates and edits
NO file under `.plan/orchestrator/` other than its own `inbox/{sender}-{seq}` message. The orchestrator
owns every other ledger write. The plan reports its outcome through its PR and its inbox message. See
`persona-plan-orchestrator/standards/orchestration-model.md` § Ledger Write-Boundary.
