# PLAN-01: Adopt the library logout-token validator

epic: api-sheriff-tokensheriff-dedup
workstream: WS-01

> Staged plan spec — one shippable unit of work, ready for `/plan-marshall` hand-off.
> This spec is SELF-SUFFICIENT: the emitted command is a one-line pointer and carries no
> brief, so every per-plan carry is authored here and nowhere else.
> See `persona-plan-orchestrator/standards/orchestration-model.md` for the tier and
> hand-off contract.

## Objective

Replace the gateway's own back-channel logout-token validator and replay guard with token-sheriff 0.9.10's
`de.cuioss.sheriff.token.validation.logout.LogoutTokenValidator`, which verifies the signature, checks the
OIDC Back-Channel Logout claim set and guards replays in one call. The operator decided on 2026-12-06 to
accept the library's stricter checks. This deletes roughly 475 lines of duplicated security logic and their
tests, and makes the gateway refuse logout tokens the specification does not allow.

## Deliverables

1. **Receiver on the library validator.** `BackchannelLogoutReceiver` holds one library
   `LogoutTokenValidator` per OIDC client, built in `BffRuntimeProducer` from the same issuer, client id
   (audience), freshness window (`BACKCHANNEL_FRESHNESS_WINDOW`) and replay capacity
   (`LOGOUT_TOKEN_REPLAY_CAPACITY`) as today, over the gateway's `@GatewayValidator` `TokenValidator`. Map
   every `LogoutTokenCheck` onto the existing `LogoutRejection` entry: `SIGNATURE`→`SIGNATURE_REJECTED`
   (or `KEY_SOURCE_UNAVAILABLE` when the issuer's key source is down, judged from the issuer status after
   the refusal as today), `TYPE`→`TYPE_MISMATCH`, `ISSUER`→`ISSUER_MISMATCH`, `AUDIENCE`→`AUDIENCE_MISMATCH`,
   `ISSUED_AT`→`IAT_OUTSIDE_WINDOW`, `EXPIRATION`→`EXPIRED`, `EVENTS`→`EVENTS_MISSING`,
   `NONCE`→`NONCE_PRESENT`, `SUBJECT_OR_SESSION`→`NO_SUB_OR_SID`, `JWT_ID`→`JTI_MISSING`,
   `REPLAYED`→`REPLAYED`, `REPLAY_GUARD_FULL`→`REPLAY_MEMORY_FULL`. Session destruction uses the result's
   `sub`/`sid`. The receiver-level reasons (`MISSING_LOGOUT_TOKEN`, `NO_IDP_DESTRUCTION_CAPABILITY`) and
   the rejection log (ApiSheriff-112, closed vocabulary, no token material) are unchanged.
   - Skills: pm-dev-java:java-core, pm-dev-java:java-cdi, pm-dev-java:java-null-safety, pm-dev-java-cui:cui-logging
   - Persona: implementer
2. **Delete the gateway copies.** Remove `bff/logout/LogoutTokenValidator`, `LogoutTokenReplayGuard`,
   `VerifiedLogoutToken` and the `LogoutTokenVerifier` seam if nothing else uses it; remove the
   "library's own logout.LogoutTokenValidator is not adopted" comment in `BffRuntimeProducer`. No
   deprecation (pre-1.0 rule).
   - Skills: pm-dev-java:java-core
   - Persona: implementer
3. **Tests.** Delete `LogoutTokenValidatorTest` and `LogoutTokenReplayGuardTest`. In
   `BackchannelLogoutReceiverTest` / `BackchannelLogoutSignatureSeamTest`, cover every mapping row above
   with a signed token, and pin each newly refused case: an `events` claim sent as a JSON string, a padded
   `typ`, a blank `sub` beside a `sid`, a non-string `jti`, a blank `nonce`. Rewire the
   `CallbackEndpointTest` fixture that builds the receiver. Keep a signed `sid`-only token accepted (closes
   the PLAN-34 follow-up "no JVM test drives the signed sid-only logout binding").
   - Skills: pm-dev-java:junit-core, pm-dev-java-cui:cui-testing
   - Persona: module-tester
4. **Documentation.** Record the stricter acceptance as a behaviour change: the authentication/BFF
   architecture page, the OIDC configuration page's back-channel section, the threat model's back-channel
   entry, and an ADR (next free number at write time; `doc/adr` currently ends at 0089 — re-derive, never
   assume) stating that the library owns logout-token validation and the five refused cases. Update
   `doc/LogMessages.adoc` only if a message text changes.
   - Skills: pm-documents:ref-asciidoc, pm-documents:ref-documentation, plan-marshall:manage-adr
   - Persona: documenter

**Done when:**

- A signed logout token whose `events` claim is a JSON string is refused with `EVENTS_MISSING`; the test
  fails at `4c7507cb` (the gateway accepts it there) and passes after.
- A signed `sid`-only logout token still destroys the matching session, and replay is still refused —
  holds at `4c7507cb` and after.
- `bff/logout/` no longer contains `LogoutTokenValidator`, `LogoutTokenReplayGuard` or
  `VerifiedLogoutToken`.
- `verify -Ppre-commit` and `verify` are green (CLAUDE.md pre-commit process), and the tree carries no
  unattributed gate churn.
- The pull request's open Sonar read at the head lists zero new-code issues and zero hotspots left to
  review, with the rules left open named. A failed read is recorded as `unknown`, never as `0`.

## Standing Constraints

- Security: no logout token accepted today that the library refuses may be accepted after; no token
  material, `sub` or `sid` in any log record (BFF-10).
- Build through the executor (`plan-marshall:build-maven:maven run`), never `mvn`/`./mvnw` directly.
- No new dependency; token-sheriff stays at 0.9.10.
- Sonar: fix by default; an in-code suppression carries a rationale; never a silent server-side
  won't-fix. A dismissal is DISMISSED ONLY ON THE OPERATOR'S SELECTION and recorded as
  `operator-selected: {issue-key}: {reason}`.

## Claim Labels

- OBSERVED: the gateway keeps its own validator and guard and says why in a comment — read at `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/quarkus/BffRuntimeProducer.java` § lines 890-904.
- OBSERVED: the library validator verifies the signature itself through `TokenValidator.verifySignature`, checks typ, iss, aud, iat window, exp, events, nonce, sub/sid, jti, and guards replays with a bounded fail-closed guard — read at TokenSheriff `token-sheriff-validation/src/main/java/de/cuioss/sheriff/token/validation/logout/LogoutTokenValidator.java` § `validate` and `firstFailedCheck` (0.9.10, commit fff5befe).
- OBSERVED: the library's `events` check requires an object-valued member whose value is an object, where the gateway also accepts a JSON-string `events` claim — read at the library file § `hasLogoutEvent` (line 303) and API-Sheriff `bff/logout/LogoutTokenValidator.java` § `hasBackchannelLogoutEventMember`; PLAN-34's execution log records the four further stricter edges.
- OBSERVED: `LogoutRejection` has one entry per library check plus the receiver-level reasons — read at `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/logout/LogoutRejection.java` and TokenSheriff `.../validation/logout/LogoutTokenCheck.java`.
- HYPOTHESIS: the issuer-status read that classifies a signature refusal as `KEY_SOURCE_UNAVAILABLE` can stay outside the library validator unchanged — confirm/refute at `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/logout/BackchannelLogoutReceiver.java` § `receive` (lines 126-180) (verify-at-outline).
- HYPOTHESIS: nothing outside `bff/logout/` uses `VerifiedLogoutToken` or the `LogoutTokenVerifier` seam — confirm/refute by grep under `api-sheriff/src/` (verify-at-outline).

## Expected Surface

- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/logout/`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/quarkus/BffRuntimeProducer.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/bff/logout/`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/bff/reserved/CallbackEndpointTest.java`
- OBSERVED: `doc/adr/`
- OBSERVED: `doc/architecture/authentication-and-bff.adoc`
- OBSERVED: `doc/configuration/authentication-and-oidc.adoc`
- OBSERVED: `doc/security-threat-model.adoc`

## Dependencies and Sequencing

- Depends on: none
- Overlaps with: PLAN-02 on `CallbackEndpointTest.java` and `doc/configuration/authentication-and-oidc.adoc`
  (below the two-file prompt threshold; may run together). PLAN-03 wires JWKS in
  `auth/TokenValidatorProducer.java`, not `BffRuntimeProducer.java` — adjacency only.
- Adjacent to: `bff/logout/RpInitiatedLogout.java` (same package, untouched; its `state` helper waits on
  Token Sheriff `client-framework-aspects`).

## Hand-Off Command

```text
/plan-marshall task="implement .plan/orchestrator/api-sheriff-tokensheriff-dedup/plans/PLAN-01-adopt-library-logout-token-validator.md"
```

## Write-Boundary

The plan implementing this spec touches only its own repository source and tests. It creates and edits
NO file under `.plan/orchestrator/` other than its own `inbox/{sender}-{seq}` message. The orchestrator
owns every other ledger write. The plan reports its outcome through its PR and its inbox message. See
`persona-plan-orchestrator/standards/orchestration-model.md` § Ledger Write-Boundary.
