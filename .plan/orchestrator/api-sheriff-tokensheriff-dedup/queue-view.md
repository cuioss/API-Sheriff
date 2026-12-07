<!-- GENERATED FILE — never hand-edit. Rendered from this epic's ledger (status.json, resume_anchor.md, queue/*.json) by `orchestrator regenerate-view --slug api-sheriff-tokensheriff-dedup`. On a merge conflict in this file, do not merge it by hand: merge the source files, run `orchestrator regenerate-view --slug api-sheriff-tokensheriff-dedup`, and `git add` the result. -->

# Queue view: Retire API Sheriff's remaining Token Sheriff duplicates

## START HERE

**Resume anchor**: Decomposed 2026-12-06: WS-01 PLAN-01 (adopt library LogoutTokenValidator) + PLAN-02 (local dedup hygiene) staged, may run together; WS-02 PLAN-03/PLAN-04 parked until token-sheriff 0.9.11 is on Maven Central (Token Sheriff epic client-framework-aspects PLAN-17/18/19, WS-06; repointed 2026-12-07 from the closed consumer-seams-0-9-11). NEXT: /plan-orchestrator next slug=api-sheriff-tokensheriff-dedup. On 0.9.11 release: re-ground PLAN-03/04 (cleanup), then queue --transition PLAN-03 --status staged and PLAN-04 likewise.
**Phase**: orchestrating
**Archived**: 0 rows in queue/archive/, 0 files in plans/archive/ and 0 charters in workstreams/archive/
**Parked**:
- PLAN-03 (WS-02)
- PLAN-04 (WS-02)
**Queue** (staged, in order):
1. PLAN-01 (WS-01)
2. PLAN-02 (WS-01)

## Ordered Queue

| # | Plan | Workstream | Status | Surface (expected) | Lane |
|---|------|------------|--------|--------------------|------|
| 1 | PLAN-01 | WS-01 | staged | api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/logout/; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/quarkus/BffRuntimeProducer.java; api-sheriff/src/test/java/de/cuioss/sheriff/gateway/bff/logout/; api-sheriff/src/test/java/de/cuioss/sheriff/gateway/bff/reserved/CallbackEndpointTest.java; doc/adr/; doc/architecture/authentication-and-bff.adoc; doc/configuration/authentication-and-oidc.adoc; doc/security-threat-model.adoc | plan-marshall |
| 2 | PLAN-02 | WS-01 | staged | api-sheriff/src/main/java/de/cuioss/sheriff/gateway/auth/AuthenticationStage.java; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/auth/JwksTrustProfileResolver.java; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/reserved/CallbackEndpoint.java; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/AuthRules.java; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/tls/EgressTrustProfileResolver.java; api-sheriff/src/test/java/de/cuioss/sheriff/gateway/auth/AuthenticationStageTest.java; api-sheriff/src/test/java/de/cuioss/sheriff/gateway/auth/JwksTrustProfileResolverTest.java; api-sheriff/src/test/java/de/cuioss/sheriff/gateway/bff/reserved/CallbackEndpointTest.java; api-sheriff/src/test/java/de/cuioss/sheriff/gateway/config/validation/rule/; api-sheriff/src/test/java/de/cuioss/sheriff/gateway/tls/; doc/configuration/authentication-and-oidc.adoc | plan-marshall |
| 3 | PLAN-03 | WS-02 | parked | api-sheriff/src/main/java/de/cuioss/sheriff/gateway/auth/IssuerKeySetStatus.java; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/auth/RetryingJwksLoader.java; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/auth/TokenValidatorProducer.java; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/quarkus/GatewayReadinessCheck.java; api-sheriff/src/main/resources/application.properties; api-sheriff/src/test/java/de/cuioss/sheriff/gateway/auth/RetryingJwksLoaderTest.java; api-sheriff/src/test/java/de/cuioss/sheriff/gateway/quarkus/GatewayReadinessCheckTest.java; doc/adr/; doc/configuration/authentication-and-oidc.adoc; doc/technical_aspects.adoc; pom.xml | plan-marshall |
| 4 | PLAN-04 | WS-02 | parked | api-sheriff/src/main/java/de/cuioss/sheriff/gateway/ConfigValidationCommand.java; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/challenge/UpstreamChallenge.java; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/client/ClientSigningKey.java; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/reserved/ClientJwksEndpoint.java; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/bff/reserved/StepUpEndpoint.java; api-sheriff/src/main/java/de/cuioss/sheriff/gateway/config/validation/rule/RuleSupport.java; api-sheriff/src/test/java/de/cuioss/sheriff/gateway/ConfigValidationCommandTest.java; api-sheriff/src/test/java/de/cuioss/sheriff/gateway/bff/challenge/; api-sheriff/src/test/java/de/cuioss/sheriff/gateway/bff/client/ClientSigningKeyTest.java; api-sheriff/src/test/java/de/cuioss/sheriff/gateway/bff/reserved/ClientJwksEndpointTest.java; api-sheriff/src/test/java/de/cuioss/sheriff/gateway/bff/reserved/StepUpEndpointTest.java; api-sheriff/src/test/java/de/cuioss/sheriff/gateway/config/validation/rule/ | plan-marshall |
