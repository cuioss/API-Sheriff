envelope_version=1
sender_type=plan
sender_id=rb-05-bff-session-flow
epic=quality-report-2026-12
kind=landing
created=2026-12-28T23:38:06Z

```landing-facts
schema=landing-facts/1
plan_id=rb-05-bff-session-flow
epic=quality-report-2026-12
pr=#760
merge_state=merged
cleanup_owed=false
deliverables_total=3
deliverables_done=3
total_tokens=unknown
harness=claude
model=claude-fable-5-2
effort=not-named
plugin_version=0.1.2351
steps=setup:done,implement:done,build-gate:done,self-review:clear,pr:done,reviews:done,merge:done
unresolved_review_threads=0
review_body_findings_total=5
review_body_findings_handled=5
sonar_open_new_issues=0
```

# Landing: PLAN-05 BFF session flow

Pull request #760, merged through the merge queue as `3167dab4` on `main` (squash of the branch `fix/05-bff-session-flow`,
final head `e238ca2e`). Worktree removed, branch pruned locally and on the remote, main checkout on `3167dab4`.

The five workflow runs of the merge commit on `main` are green: Maven Build with `deploy-snapshot`, Integration Tests,
Demo Client E2E, Config Validation, Scorecard.

Executor 0.1.2351, lane 0.1.2358: a skew of 7 in the last number, inside the owner's allowance of 10.

The copy of the spec in the main checkout and the one in the ledger worktree differed in one line: `Depends on: none`
against `Depends on: PLAN-10`. PLAN-10 had landed as #758 and was the base of the branch, so nothing followed from it.

## Deliverables

1. **Sealed session cookie codec** (QR-215, QR-244, QR-245): done.
2. **Reserved endpoints** (QR-030, QR-049, QR-093, QR-164, QR-166, QR-235): done.
3. **Session documentation** (QR-063, QR-160, QR-162, QR-163): done.

All in pull request #760. 57 files.

## Done when

- **Regression test for every HIGH or MEDIUM finding, positive and negative case.** QR-030:
  `GatewayEdgeRouteBffWiringTest.refusedBackchannelLogoutIsMetered` with its control. QR-049:
  `ScopedEngineFlowsTest.shouldRefuseAFailedDiscovery`, `shouldStartTheLegWhenDiscoveryResolves`, and the `502` pair in
  `BffRuntimeProducerTest`. QR-063 is a documentation finding; `ReservedPathRegistryTest.shouldReserveNoLogoutPathWhenTheKeyIsOmitted`
  pins what the code does and cannot fail at the base.
- **Fails at `f77c0834`, passes at head.** Not shown by a checkout of `f77c0834`: the tests use the new signatures and do
  not compile there. The base state was produced by disabling the six fixes in the main sources at the head: 79 tests
  failed, all of them the new or re-pinned tests of QR-030, QR-049, QR-093, QR-235, QR-166, QR-215 and QR-245; every
  control stayed green. At the head they pass.
- **LOW and INFO corrected, with a test where behavioural.** See Findings.
- **Findings that do not reproduce.** None; all 13 reproduced.
- **`verify -Ppre-commit` and `verify` green, no unattributed churn.** `verify -Ppre-commit` green on the final head
  `e238ca2e`: 7590 + 187 + 1760 tests in `api-sheriff`, 318 and 203 in the modules after it. Each run rewrote 483 files by
  removing one blank line between import groups, churn `main` carries, reverted each time. A plain `verify` was green on
  `a699c592`; the four later heads are covered by the gate run alone (see Decisions).
- **Sonar at the head.** `read_open_issues` on the analysis of `e238ca2e`: 0 open issues, 0 hotspots. Quality gate OK,
  new-code coverage 96.5 %. No rule left open.

## Hypotheses

All confirmed by reading the code at the base `89ab86e5`:

- QR-030: `BackchannelLogoutEndpoint.java:115-137` returns outcome records; nothing recorded `LOGOUT_TOKEN_INVALID`.
- QR-049: `BffRuntimeProducer.java:737,750,855` evaluated `metadata.get()` outside `ScopedEngineFlows.pushed`
  (`ScopedEngineFlows.java:299-313`). Existing tests pinned the escaping `TransportException`.
- QR-063: `ReservedPathRegistry.java:239`, `BffRuntimeProducer.java:1702`: no default for `oidc.logout.path`.
- QR-093: `CallbackEndpoint.java:428-433` caught `TokenSheriffException` only; the engine's `exchange` throws
  `IllegalStateException` (read from the class file).
- QR-235: `CallbackEndpoint.java:424-426` answered the error response before any `iss` check.
- QR-166: `OidcClientRules.java:383-410` checked same-origin only; `final_redirect` had no rule.
- QR-215: `SealedSessionCookieCodec.java:579-582`: associated data was name, version, key id.
- QR-244: `CookieKeyMaterial.java:194-203`: a one-byte key id. QR-245: `CookieKeyMaterial.java:267-284`: length only.
- QR-160, QR-162, QR-163, QR-164: the documented statements, compared with the code by a documentation agent.

One premise of the report was incomplete. QR-049 names a `500` for a failed discovery. That held on the reserved login
path. On a session route the answer was the uniform `404` of an unexpected failure before the trust boundary
(`PRE_TRUST_INTERNAL_FAILURE`, ADR-0073). It is now `502` under `UPSTREAM_ERROR` on both.

## Findings

Every finding is fixed in `3167dab4` (pull request #760).

| Finding | Severity | State |
|---|---|---|
| QR-030 | MEDIUM | fixed: every `400` of the back-channel logout is counted under `LOGOUT_TOKEN_INVALID` |
| QR-049 | MEDIUM | fixed: a failed discovery is a refusal, `502`, reason `discovery-failed`, WARN `ApiSheriff-132` |
| QR-063 | MEDIUM | fixed (documentation): `oidc.logout.path` has no default |
| QR-093 | LOW | fixed: the engine's `IllegalStateException` of the exchange answers `400` |
| QR-160, QR-162, QR-163 | LOW | fixed (documentation) |
| QR-164 | LOW | fixed (documentation) |
| QR-166 | LOW | fixed: boot rules for `oidc.logout.final_redirect` and `oidc.login.default_return_url` |
| QR-215 | INFO | fixed: issuer and client id are authenticated with the cookie, format version 3 |
| QR-235 | INFO | fixed: an error response is checked for its issuer before a re-drive |
| QR-244 | INFO | fixed: statements corrected, no behaviour change |
| QR-245 | INFO | fixed: a placeholder key is refused at boot |

Not reproducible: none. Deferred: none.

## Decisions taken without asking

- **QR-244**: the statements about the key id were corrected; the id was not widened. Widening changes the wire layout
  for a difference in the log record only.
- **QR-215**: the cookie binds issuer and client id, no deployment id, since replicas must share sessions. The change
  forces one re-login.
- **QR-245**: a placeholder is one block of up to 16 bytes repeated, or a counting sequence. It is no entropy test.
- **QR-166**: `final_redirect` may lie on another host and may name the login path. On the gateway's host, any scheme
  and port, it is held to the gateway's rules: `http://localhost:4200/logout` is refused when the gateway runs on
  `localhost` with `logout.path: /logout`. Three reviews extended the rule: a port above 65535 and a numeric host other
  than a dotted-quad IPv4 address are refused; an omitted key is judged by its default `/`; hosts are compared as a
  browser resolves them (letter case, trailing dot, IPv6 spelling), within their address family.
- **QR-030**: only the `400` is counted, not the `404` of the capability gate. The log latch is unchanged; the metric
  carries the rate.
- **QR-235**: a failed issuer check is refused like a failed exchange.
- **QR-049**: reuses the record `ApiSheriff-132`. On a session route the answer changes from the uniform `404` to an
  honest `502`. A session route discloses itself by the login it negotiates (ADR-0073), and `UPSTREAM_ERROR` charges no
  source address, as before.
- **QR-093**: the binding of the code-exchange seam translates the engine call alone. An `IllegalStateException` a
  gateway collaborator throws while the engine calls it is translated too and answers `400`.
- **Persona of deliverable 2** (`persona-implementer`) was not loaded; the work ran under the skills of deliverable 1.
- **Evidence for "fails at `f77c0834`"** by disabling the fixes, as described above.
- **No plain `verify` on the last four heads.** The gate rewrote only blank lines, so the tree it tested compiles to the
  same code as the committed one.
- **Three heads were pushed before a local build of them had run**, because the local queue stood at over an hour and
  CI runs the same tests in 25 minutes. One of them (`bc6b7246`) failed one test in CI, fixed in `dcbb27a3`.
- **Commits no reviewer saw as a whole**: `e238ca2e`. CodeRabbit's last full review is of `d215b762`; it was rate-limited
  at the push of `e238ca2e`, verified that fix in its thread and resolved it. Sourcery skipped the pull request.
- **Review counts**: 10 inline threads, all resolved. 5 findings in review bodies that had no thread, my count and the
  gate's.

## Questions asked

None.

## Residue

- **Deferred review finding**: generate the reason list of `ApiSheriff-132` in `doc/LogMessages.adoc` and
  `BffLogMessages` from `ScopedEngineFlows.Reason`. The catalogue is hand-maintained as a whole; CodeRabbit accepted
  the deferral. Owner: the orchestrator, as a follow-up.
- The engine's `IssValidator` writes an unlatched WARN per issuer mismatch. With QR-235 an error response can now
  produce it. A latch belongs in token-sheriff.
- `CallbackEndpoint`'s constructor has 9 parameters under its existing `java:S107` suppression (8 before).
- The edge test of QR-030 covers the `400` of a missing logout token. The rejected-token `400` is covered at the
  endpoint only.
- A dotted-quad host with a trailing dot (`https://93.184.216.34./bye`) is refused as a landing target: the JDK reads no
  host from it.
- The 483-file blank-line rewrite of `verify -Ppre-commit` is still on `main` and costs every run an attribution.
- **What the runbook missed**: no local gate runs the integration suite. Two integration tests held a value this change
  moved (`BffCookieSessionIT` the format version, found by the review agent; `BffTlsRelaxationIT` the event of a refused
  login, found by CI after the push).
- One run of the quality gate was killed by the kernel for lack of memory while other sessions built; it was run again
  alone (`--no-parallel`).
