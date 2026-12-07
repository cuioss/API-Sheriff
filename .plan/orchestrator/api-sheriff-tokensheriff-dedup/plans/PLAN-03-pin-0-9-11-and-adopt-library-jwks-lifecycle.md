# PLAN-03: Pin Token Sheriff 0.9.11 and adopt the library JWKS lifecycle

epic: api-sheriff-tokensheriff-dedup
workstream: WS-02

> Staged plan spec — PARKED until Token Sheriff 0.9.11 is on Maven Central. Re-ground every claim below
> against the released 0.9.11 API before unparking (`/plan-orchestrator cleanup`).
> This spec is SELF-SUFFICIENT: the emitted command is a one-line pointer and carries no
> brief, so every per-plan carry is authored here and nowhere else.
> See `persona-plan-orchestrator/standards/orchestration-model.md` for the tier and
> hand-off contract.

## Objective

Move API Sheriff to Token Sheriff 0.9.11 and delete the gateway's `RetryingJwksLoader` (~1,040 lines) now
that the library's opt-in unknown-kid refresh installs a key set by the comparison-basis rule and its issuer
status distinguishes never-loaded from loaded-but-degraded (Token Sheriff epic `client-framework-aspects`
PLAN-17, formerly `consumer-seams-0-9-11` PLAN-01). The gateway keeps its configuration keys and readiness payload; only the machinery behind them
moves to the library.

## Deliverables

1. **Version bump.** Set `version.token-sheriff` to `0.9.11` in the root `pom.xml` and re-measure the
   token-sheriff-bom ordering comment as that comment requires (Quarkus line, smallrye-config
   convergence). Record every library behaviour change the release notes name in the PR.
   - Skills: pm-dev-java:manage-maven-profiles
   - Persona: implementer
2. **Library JWKS lifecycle.** In `auth/TokenValidatorProducer`, build each HTTP issuer's loader with the
   library's `unknownKidRefreshWindow` (from `jwks.unknown_kid_refresh_window_seconds`, gateway default 30 s
   kept) and `initialLoadRetry(true)`, and pass the library loader straight to `IssuerConfig`. Delete
   `auth/RetryingJwksLoader` and `RetryingJwksLoaderTest`. Decide at outline how a `file` source keeps its
   failed-first-load retry (the library retry is HTTP-only today) — keep a minimal gateway retry for files
   or accept a file read once at boot, and record which.
   - Skills: pm-dev-java:java-core, pm-dev-java:java-cdi, pm-dev-java:java-quarkus
   - Persona: implementer
3. **Readiness on the library view.** Rebuild `auth/IssuerKeySetStatus` (or replace it) on
   `TokenValidator.getIssuerStatuses()` and the new load-state accessors, so `GatewayReadinessCheck` keeps
   its `jwks: loading` vs `jwks: unavailable` split and its no-disclosure rule (counts and verdicts only, no
   URL, host or key id). The extension's own health probes stay excluded unless the outline shows the
   library probe now carries every datum the gateway publishes (ADR-0027/ADR-0074 re-evaluation).
   - Skills: pm-dev-java:java-quarkus, pm-dev-java:java-core
   - Persona: implementer
4. **Tests.** Port the gateway's adversarial unknown-kid legs to an end-to-end check through the library
   loader (invented-kid spray followed by a real rotation is picked up within one window); readiness
   readings never-loaded / loaded / degraded / recovered; the version-bump convergence guard.
   - Skills: pm-dev-java:junit-core, pm-dev-java-cui:cui-testing, pm-dev-java-cui:cui-http-testing
   - Persona: module-tester
5. **Documentation.** Amend ADR-0063 (the wrapper is gone; the library owns the rule), ADR-0027 and
   ADR-0074 (readiness source), the JWKS section of the authentication/OIDC configuration page and of
   `doc/technical_aspects.adoc`; release-note-relevant behaviour changes in the threat model if any.
   - Skills: pm-documents:ref-asciidoc, pm-documents:ref-documentation, plan-marshall:manage-adr
   - Persona: documenter

**Done when:**

- `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/auth/RetryingJwksLoader.java` no longer exists and
  `version.token-sheriff` is `0.9.11`.
- An invented-kid spray followed by a genuine key rotation is picked up within one refresh window — a test
  that holds at `4c7507cb` (through the wrapper) and after (through the library).
- The readiness payload reports `loading` before the first load and `unavailable` for a degraded issuer —
  holds at `4c7507cb` and after.
- `verify -Ppre-commit`, `verify` and `verify -Pintegration-tests -pl integration-tests -am` are green.
- The pull request's open Sonar read at the head lists zero new-code issues and zero hotspots left to
  review, with the rules left open named. A failed read is recorded as `unknown`, never as `0`.

## Standing Constraints

- Do not start before Token Sheriff 0.9.11 resolves from Maven Central.
- Security: the rotation-pickup and no-disclosure properties ADR-0063 and ADR-0027 state must hold after
  the deletion; a weaker library rule is a blocker, reported back to Token Sheriff, not worked around.
- Build through the executor. The version bump is the only dependency change.
- Sonar: fix by default; in-code suppression only with a rationale; a dismissal only on the operator's
  selection, recorded as `operator-selected: {issue-key}: {reason}`.

## Claim Labels

- OBSERVED: the gateway wraps every issuer's library loader in `RetryingJwksLoader`, adding a fast first-load retry, a comparison-basis unknown-kid refresh with key-set retirement, and a readiness key-set state — read at `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/auth/RetryingJwksLoader.java` § class Javadoc and `auth/TokenValidatorProducer.java` § `toJwksLoader` (lines 266-297).
- OBSERVED: PLAN-34 dropped adopting the 0.9.10 knobs because the library's kid-holding rule can be abused — read at `.plan/local/archived-plans/2026-11-25-plan-34-adapt-to-token-sheriff-0-9-10/solution_outline.md` § Dropped and kept-back parts.
- HYPOTHESIS: Token Sheriff 0.9.11 ships the comparison-basis install rule and never-loaded / last-successful-load accessors on `IssuerStatusView` — confirm/refute against the released `token-sheriff-validation` 0.9.11 jar, `IssuerStatusView` and `HttpJwksLoader` (verify-at-outline; staged in TokenSheriff `client-framework-aspects` PLAN-17).
- HYPOTHESIS: the library initial-load retry does not cover a `file` JWKS source — confirm/refute at the 0.9.11 `JwksLoaderFactory.createFileLoader` (verify-at-outline).

## Expected Surface

- OBSERVED: `pom.xml`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/auth/RetryingJwksLoader.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/auth/TokenValidatorProducer.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/auth/IssuerKeySetStatus.java`
- OBSERVED: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/quarkus/GatewayReadinessCheck.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/auth/RetryingJwksLoaderTest.java`
- OBSERVED: `api-sheriff/src/test/java/de/cuioss/sheriff/gateway/quarkus/GatewayReadinessCheckTest.java`
- HYPOTHESIS: `api-sheriff/src/main/resources/application.properties` — only if the health-probe exclusion changes (verify-at-outline)
- OBSERVED: `doc/adr/`
- OBSERVED: `doc/configuration/authentication-and-oidc.adoc`
- OBSERVED: `doc/technical_aspects.adoc`

## Dependencies and Sequencing

- Depends on: none (gated by its `parked` status on the external release, not by a queue row)
- Overlaps with: `doc/configuration/authentication-and-oidc.adoc` with PLAN-01/02 (WS-01, shipped
  first). PLAN-04 does not touch `pom.xml`; it depends on this plan for the version bump.
- Adjacent to: `auth/JwksTrustProfileResolver` (PLAN-02 merges its resolution path; untouched here).

## Hand-Off Command

```text
/plan-marshall task="implement .plan/orchestrator/api-sheriff-tokensheriff-dedup/plans/PLAN-03-pin-0-9-11-and-adopt-library-jwks-lifecycle.md"
```

## Write-Boundary

The plan implementing this spec touches only its own repository source and tests. It creates and edits
NO file under `.plan/orchestrator/` other than its own `inbox/{sender}-{seq}` message. The orchestrator
owns every other ledger write. The plan reports its outcome through its PR and its inbox message. See
`persona-plan-orchestrator/standards/orchestration-model.md` § Ledger Write-Boundary.
