envelope_version=1
sender_type=plan
sender_id=rb-06-management-plane-and-build-wiring
epic=quality-report-2026-12
kind=landing
created=2026-12-29T15:33:50Z

```landing-facts
schema=landing-facts/1
plan_id=rb-06-management-plane-and-build-wiring
epic=quality-report-2026-12
pr=#763
merge_state=merged
cleanup_owed=false
deliverables_total=4
deliverables_done=4
total_tokens=unknown
harness=claude
model=claude-fable-5-2
effort=not-named
plugin_version=0.1.2351
steps=setup:done,implement:done,build-gate:done,self-review:clear,pr:done,reviews:done,merge:done
unresolved_review_threads=0
review_body_findings_total=1
review_body_findings_handled=1
sonar_open_new_issues=0
```

# Landing: PLAN-06 management plane and build wiring

PR #763, merged through the merge queue as `3c7a194d` on 2026-12-29. 45 files. Branch commits before the squash:
`328d1778`, `8122d935`, `d0b9c943`, `d1b4c9cb`, `50c79c91`, `0c49b254`, `29ed5c3a`.

## Deliverables

- D1 (QR-010, QR-027, QR-067, QR-068, NEW-A-01, QR-083, QR-210, QR-214, QR-247): done, #763.
- D2 (QR-046, QR-084, QR-213): done, #763.
- D3 (QR-056, QR-124): done, #763.
- D4 (QR-211, QR-212, QR-248): done, #763; QR-211 not reproducible, parts of QR-248 deferred (below).

"Done when":

1. Regression tests for every HIGH and MEDIUM finding fail at `f77c0834` and pass at the head. Base run:
   the head's test files applied to a scratch worktree at `f77c0834`, six classes failing for the asserted reason
   (QR-010 `http.server.requests{uri=/proxy/<segment>?access_token=<secret>}`; QR-027 3 of 5; QR-067 counted 0.0,
   expected 2.0; QR-068; QR-046; QR-056). Each has a positive and a negative or control case.
2. LOW and INFO corrected; tests for QR-083, QR-247, QR-084, QR-124.
3. QR-211 reported as not reproducible.
4. `verify -Ppre-commit` and `verify` green through the executor at the merged head `29ed5c3a` (10154 tests). Every
   gate run rewrote about 138 files this branch did not write (import and blank-line churn); reverted each time.
   The formatting of the branch's own new files was kept once (`50c79c91`).
5. Sonar at `29ed5c3a`: 0 open issues, 0 hotspots, count confirmed, quality gate OK, new-code coverage 97.9 %.
6. This list.

## Hypotheses

- QR-010: confirmed by a run. With the binder on, `http.server.requests` carries the raw path and query of a
  request on the catch-all route. Fixed by `quarkus.micrometer.binder.http-server.enabled=false`.
- QR-067: confirmed. The source-gate 429 and the admission 503 returned before the end handler that records the
  request was registered (`GatewayEdgeRoute.handle`).
- QR-056: confirmed. Both shutdown observers ran at the default priority, so their order was not defined.
- QR-211: refuted at the head, see Findings.
- New, found by the reviewer and confirmed in code: an established WebSocket relay is never counted on
  `sheriff_requests_total`, because the upgrade ends no HTTP response (`WebSocketRelayStage`, `TerminalDispatch`).
  Predates this plan; now documented, not changed.

## Findings

| Id | Result |
|---|---|
| QR-010 | fixed, `3c7a194d` (binder off; `ManagementMetricsRequestLabelTest`, `ShippedApplicationPropertiesTest`) |
| QR-027 | fixed, `3c7a194d` (loopback in every recipe, guide sentence; `ContainerRecipeContractTest`) |
| QR-067 | fixed, `3c7a194d` (refusals counted under `<no-route>`, WARN ApiSheriff-156 once per 60 s per reason) |
| QR-068 | fixed, `3c7a194d` (builder image pinned by digest; `check-image-pins.py`; release step refuses an unpinned or doubly declared builder) |
| NEW-A-01 | fixed as a statement, `3c7a194d` (observability page section on what the port discloses, threat model GW-10) |
| QR-083 | fixed, `3c7a194d` (native resource includes limited to `schema/*.json`, `portal/*.html`) |
| QR-210 | fixed, `3c7a194d` (readiness and `jwks.max_staleness_seconds` text) |
| QR-214 | fixed, `3c7a194d` |
| QR-247 | fixed, `3c7a194d` (`USER 65532:65532` in `Dockerfile.native`) |
| QR-046 | fixed as a warning plus contract test, `3c7a194d`; the publish wiring itself deferred, owner: operator (release setting) |
| QR-084 | fixed, `3c7a194d` (enforcer rule refuses an unknown `compose-sample.variant`) |
| QR-213 | fixed, `3c7a194d` (re-measured version, pin and instance-count comments) |
| QR-056 | fixed, `3c7a194d` (explicit observer priorities; `ShutdownObserverOrderContractTest`) |
| QR-124 | fixed, `3c7a194d` (four architecture tests tightened, each states its limits) |
| QR-211 | not reproducible: `.github/workflows/benchmark.yml:219-225` already mints the App token in the `deploy` job, scoped to `cuioss.github.io` (#756, `00d6960d`) |
| QR-212 | fixed, `3c7a194d` (`config-validation.yml` triggers on the four compose files) |
| QR-248 | fixed in part, `3c7a194d` (`claude.yml`: author-association gate, job-level concurrency, id-token comment). Deferred, owner: operator: a concurrency group for `release.yml`, `egress-policy: block`, the `allowed_tools` of `claude.yml`, anything in `.github/project.yml` |

## Decisions taken without asking

- QR-010 by switching the binder off, not by relabelling it.
- QR-067: both pre-admission refusals are counted under `<no-route>`; a routine drain writes one WARN per window.
- NEW-A-01: documented; nothing is disclosed less than before.
- QR-046: warning and contract test only.
- QR-248: `release.yml` gets no concurrency group, because a later trigger could replace a waiting release.
- QR-124: `OptionalInt` and `OptionalLong` fields documented as outside the rule.
- Review: one CodeRabbit thread declined (derive the enforcer's accepted values in Maven); it would need a further
  plugin. `ComposeSampleVariantGuardWiringTest` binds the list instead.
- Sonar `java:S8786` of the first analysis fixed by removing the regular expression, not suppressed.
- Full builds ran with `--no-parallel --timeout 1800` after the first gate run was killed by the kernel for memory.
- Commits and reviews: CodeRabbit reviewed `50c79c91` and `0c49b254`. For `29ed5c3a` (test-only: two test classes)
  its check passed and it posted no review entry and no reply in the two threads that commit answers; the threads
  were resolved after one wait. No commit went unreviewed by the check; `29ed5c3a` has no written review.
- Sourcery did not review (allowance used up); optional.
- Versions: executor and plugin 0.1.2351, lane 0.1.2358; skew of 7 in the last number, continued as allowed.
- The CodeRabbit summary section in the pull request body was kept; the squash commit carries it.

## Questions asked

None.

## Residue

- The integration-test compose stack publishes its management ports on every interface (`"190xx:9000"`); not
  changed, follow-up.
- `BodyLimitActivationWiringTest.java:53` and ADR-0075:160 state older instance counts; `application.properties:231,508`
  cite behaviour as read at Quarkus 3.40.1.
- The refusal of an unknown compose-sample variant is proven by three manual `validate` runs and a wiring test, not
  by a test that runs Maven. The shutdown order has a contract test on the priorities, no behavioural test.
- An established WebSocket relay is not counted on `sheriff_requests_total`; documented, counting it is open.
- `check-image-pins.py` reports 17 other stale pins; they belong to release step 0.
- Skills `java-core`, `java-security` and `cui-testing` named by the spec were not loaded as separate calls.
- Mistake of this run: after the killed gate build I started the next one without reverting the tree it had left;
  the churn was attributed and reverted after the green run, and `verify` was run on the committed tree.
- The first `verify -Ppre-commit` was killed by the kernel (out of memory) while builds of other sessions ran.
