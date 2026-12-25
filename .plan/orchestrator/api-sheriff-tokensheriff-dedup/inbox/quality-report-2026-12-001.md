envelope_version=1
sender_type=orchestrator
sender_id=quality-report-2026-12
epic=api-sheriff-tokensheriff-dedup
kind=finding
created=2026-12-25T10:45:48Z

# Token-validation findings of the 2026-12 quality report

Source: `doc/quality-report/findings.adoc` (on `main` since `f77c0834`), reviewed at `1547a67d`, each confirmed by the adversarial verification. The operator routed these three to this epic on 2026-12-25 because their fix sits on the Token Sheriff seam (`auth/TokenValidatorProducer`), not in the quality-report epic.

- QR-022 (MEDIUM) — An access token validated and cached while its signing key was published stays accepted through token-sheriff's `AccessTokenCache` after the key is withdrawn. Location: `api-sheriff/src/main/java/de/cuioss/sheriff/gateway/auth/TokenValidatorProducer.java:209`.
- QR-023 (MEDIUM) — An ID token (or any other token type the issuer signs) is accepted on a bearer route with no required scope, because the gateway never sets the expected token type. Location: `TokenValidatorProducer.java:313` ff.
- QR-040 (MEDIUM) — Leaving out `issuers[].audience` turns audience validation off with no boot WARN, and the threat model lists the control as COVERED. Location: `TokenValidatorProducer.java:322` ff.

Requested disposition: stage them into an open plan of this epic (or a new one), deciding per finding whether the fix is a gateway configuration default, a boot refusal, or a Token Sheriff change. Related test gap in the quality-report epic: QR-058 (no expired or algorithm-confused token test), owned by PLAN-07 there.
