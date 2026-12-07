# PLAN-04: Adopt the challenge, key-material and sanitiser seams

epic: api-sheriff-tokensheriff-dedup
workstream: WS-02

> Staged plan spec — PARKED until Token Sheriff 0.9.11 is on Maven Central. Re-ground every claim below
> against the released 0.9.11 API before unparking (`/plan-orchestrator cleanup`).
> This spec is SELF-SUFFICIENT: the emitted command is a one-line pointer and carries no
> brief, so every per-plan carry is authored here and nowhere else.
> See `persona-plan-orchestrator/standards/orchestration-model.md` for the tier and
> hand-off contract.

## Objective

Replace four gateway copies with the Token Sheriff 0.9.11 seams staged for them (Token Sheriff epic
`client-framework-aspects` PLAN-18 and PLAN-19, formerly `consumer-seams-0-9-11` PLAN-02 and PLAN-03): the RFC 9110 `WWW-Authenticate` lexer and its
render-and-reparse round trip, the PEM key-pair parser and copied P-256 check, the hand-built publishable
JWK, and the gateway's own CWE-117 escaper. Operator-facing behaviour — boot refusal texts naming the
configuration field, problem responses, log records — stays as it is.

## Deliverables

1. **Challenge parsing.** In `bff/challenge/UpstreamChallenge`, read upstream `WWW-Authenticate` lines
   through the library's multi-challenge parser and hand the parsed challenge to `StepUpChallengeParser` /
   `InsufficientScopeChallengeParser` directly; delete the gateway lexer (`listElements`, `schemeOf`,
   `readParameter`, `unquote`, `isTokenChar`) and `render()`. Keep the gateway's own policy bounds (at most 8
   scope tokens of 128 characters) and the agreement check across several Bearer challenges. In
   `bff/reserved/StepUpEndpoint`, build the re-drive challenge with the library's
   `insufficient_user_authentication` builder instead of `challengeOf`/`quoted`.
   - Skills: pm-dev-java:java-core, pm-dev-java:java-security
   - Persona: implementer
2. **Key material.** In `bff/client/ClientSigningKey`, read the PEM file through `KeyFiles.readBounded` and
   parse it with `PemKeyPairLoader.load(byte[], KeyPairPolicy)`; map each typed refusal reason onto the
   current operator text prefixed with the configuration field. Delete `parseBlocks`, `beginLabelOf`,
   `singleBlock`, `decode`, `proveHalvesMatch`, `p256Parameters`, `isOnCurve`. In
   `bff/reserved/ClientJwksEndpoint` and `ClientSigningKey`, publish the JWK through the library's
   publishable-JWK builder and drop the gateway's private-member guard.
   - Skills: pm-dev-java:java-core, pm-dev-java:java-security
   - Persona: implementer
3. **Sanitiser.** Replace `RuleSupport.renderForMessage` / `renderForLog` / `escapeForgingCharacters` /
   `forgesOrDisguises` / `escapedCauseChain` and `ConfigValidationCommand.isReplacedCharacter` with the
   library's Unicode-preserving escape mode and cause-chain helper; keep the gateway's 60-character cap and
   message wording.
   - Skills: pm-dev-java:java-core, pm-dev-java:java-security
   - Persona: implementer
4. **Tests.** Every `UpstreamChallengeTest` / `StepUpEndpointTest` case holds; every
   `ClientSigningKeyTest` refusal text holds; the published JWK is byte-identical; every `RuleSupport` and
   `ConfigValidationCommand` escaping case holds (format characters, lone surrogates, umlauts kept).
   - Skills: pm-dev-java:junit-core, pm-dev-java-cui:cui-testing
   - Persona: module-tester

**Done when:**

- `UpstreamChallenge` no longer contains a header lexer or `render()`, `ClientSigningKey` no longer parses
  PEM, and `RuleSupport` no longer escapes characters itself.
- Every existing test of the four areas holds at `4c7507cb` and after, with no expected value changed except
  where a library refusal text is deliberately mapped (each such case named in the PR).
- `verify -Ppre-commit` and `verify` are green, and the tree carries no unattributed gate churn.
- The pull request's open Sonar read at the head lists zero new-code issues and zero hotspots left to
  review, with the rules left open named. A failed read is recorded as `unknown`, never as `0`.

## Standing Constraints

- Do not start before Token Sheriff 0.9.11 resolves and PLAN-03 (the version bump) has shipped.
- No operator-visible refusal text, problem response or log record changes meaning; a change in wording is
  named in the PR.
- Build through the executor; no dependency change.
- Sonar: fix by default; in-code suppression only with a rationale; a dismissal only on the operator's
  selection, recorded as `operator-selected: {issue-key}: {reason}`.

## Claim Labels

- OBSERVED: `UpstreamChallenge` carries its own RFC 9110 challenge-list lexer and re-renders a parsed challenge for `StepUpChallengeParser` — read at `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/challenge/UpstreamChallenge.java` § `listElements`..`isTokenChar` (lines ~301-458) and `render` (lines ~268-289).
- OBSERVED: `ClientSigningKey` re-implements the PEM parse and copies the library's private P-256 check — read at `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/client/ClientSigningKey.java` § lines 322-483 and class Javadoc lines 72-76.
- OBSERVED: `RuleSupport` holds a second CWE-117 escaper and an escaped cause chain; `ConfigValidationCommand` a third replacement routine — read at `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/RuleSupport.java` § lines 153-276 and `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/ConfigValidationCommand.java` § `isReplacedCharacter` (lines 347-352).
- HYPOTHESIS: Token Sheriff 0.9.11 ships a public multi-challenge parser, parsed-challenge overloads, an `insufficient_user_authentication` builder, `PemKeyPairLoader.load(byte[], KeyPairPolicy)` with typed reasons, a publishable-JWK builder and a Unicode-preserving sanitiser mode with a cause-chain helper — confirm/refute against the released 0.9.11 client and validation jars (verify-at-outline; staged in TokenSheriff `client-framework-aspects` PLAN-18 and PLAN-19).
- HYPOTHESIS: the gateway's 8-token/128-character scope bound in `UpstreamChallenge.InsufficientScope.of` is gateway policy that stays — confirm/refute at `UpstreamChallenge.java` § `InsufficientScope.of` (lines ~146-167) (verify-at-outline).

## Expected Surface

- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/challenge/UpstreamChallenge.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/reserved/StepUpEndpoint.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/client/ClientSigningKey.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/reserved/ClientJwksEndpoint.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/RuleSupport.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/ConfigValidationCommand.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/bff/challenge/`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/bff/reserved/StepUpEndpointTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/bff/reserved/ClientJwksEndpointTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/bff/client/ClientSigningKeyTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/config/validation/rule/`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/ConfigValidationCommandTest.java`

## Dependencies and Sequencing

- Depends on: PLAN-03
- Overlaps with: PLAN-02 on `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/config/validation/rule/`
  (PLAN-02 ships first, in WS-01).
- Adjacent to: `bff/login/ScopedEngineFlows` and `quarkus/BffRuntimeProducer.sessionSatisfiesChallenge` —
  untouched; their library seams are routed to Token Sheriff `client-framework-aspects` (epic Watches).

## Hand-Off Command

```text
/plan-marshall task="implement .plan/orchestrator/api-sheriff-tokensheriff-dedup/plans/PLAN-04-adopt-challenge-key-material-and-sanitiser-seams.md"
```

## Write-Boundary

The plan implementing this spec touches only its own repository source and tests. It creates and edits
NO file under `.plan/orchestrator/` other than its own `inbox/{sender}-{seq}` message. The orchestrator
owns every other ledger write. The plan reports its outcome through its PR and its inbox message. See
`persona-plan-orchestrator/standards/orchestration-model.md` § Ledger Write-Boundary.
