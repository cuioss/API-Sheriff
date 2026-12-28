envelope_version=1
sender_type=plan
sender_id=rb-10-cui-http-3-4-upgrade
epic=quality-report-2026-12
kind=landing
created=2026-12-28T02:28:14Z

```landing-facts
schema=landing-facts/1
plan_id=rb-10-cui-http-3-4-upgrade
epic=quality-report-2026-12
pr=#758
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
review_body_findings_total=6
review_body_findings_handled=6
sonar_open_new_issues=0
```

# Landing: PLAN-10 — Land the cui-http 3.4 upgrade and its path-parameter rule

Pull request #758, merged through the merge queue as `89ab86e5` on 2026-12-28. Final head `bfece843`.
PR #757 (the bare bump) is closed as superseded, with a comment naming #758.
Executor 0.1.2351, lane 0.1.2355 at the start and 0.1.2357 at the end (last number only, distance at most 6).

## Deliverables

- **D1 — upgrade.** Done. Root `pom.xml` names `cui-quarkus-parent` 2.3.1; cui-http 3.4 with no override.
  `SecurityConfigurations.builderSeededFrom` copies `allowPathParameters`; the component tripwire reads 30.
  `verify` at `2a237eea`: `default-test` 7426 run / 0 failed, `quarkus-fork-tests` 187 / 0, `isolated-fork-tests` 1750 / 0.
- **D2 — QR-003.** Done. The pre-route check judges a `;` (literal or `%3B`) under the gateway-wide profile;
  `CanonicalPathGuard` keeps only `%2f` / `%5c`. No new key.
  `GatewayEdgePathParameterTest` (31 cases, protected `/admin` beside public `/`): 16 fail at `00d6960d`, all pass at head.
- **D3 — QR-188.** Done. `LocationPathReview.refusalReason(path, PathParameterPolicy)`. Client-requested paths follow
  the gateway-wide profile; gateway-served paths (reserved OIDC paths, `portal.path`) refuse `;` and any percent-encoded
  character under every profile in one place (`PortalRules.canonicalPathRefusal`). Boot message is fixed text.
- **D4 — QR-194.** Done. Section "What `lenient` admits in a path" (`[[_the_lenient_profile]]`) with the six points,
  linked from the `lenient` row, "path safety", `doc/user/edge-security.adoc` and GW-01. Twelve pages, ADR-0024 and
  ADR-0089 (as amendments) updated. Link check: 0 broken.

### Quality-report findings

| Finding | Status |
|---|---|
| QR-003 (HIGH) | fixed under `strict`, `paranoid` and a gateway-wide `minimal`; accepted, documented risk under `lenient` (operator decision of 2026-12-27) |
| QR-188 | fixed |
| QR-194 | fixed |

### "Done when"

All met as written. Integration-test profile: green in the CI job of the pull request
(`SecurityProfileModeIT` 15 run / 0 failed against the native image, 440 integration tests), not locally (see Findings).
`verify -Ppre-commit` green at `cce9cc01` and at `bb162bf6`, `verify` green at `2a237eea`.
Sonar at `bfece843`: 0 open issues, 0 hotspots, gate OK, coverage of new code 99.1 %.

### The 13 failures of the bare upgrade (run at `65fcccad`, 9165 tests)

| Execution | Test | Cause | Fix |
|---|---|---|---|
| default-test | `ReservedPathRulesTest.shouldRefuseANonCanonicalPath` [5], [16] | the review refuses the `;` itself with another reason | D3: fixed reason text naming the matrix parameter |
| default-test | `ServerModeCookieHeaderCapTest.declaredKeyNeverLowersTheBaseline` | seeded builder dropped `allowPathParameters` | D1: copy the component |
| isolated-fork-tests | `GatewayEdgeRouteTest`: `appliesDeclaredExtendedAsciiOverrideToEveryPreset`, `authorizationCarveOutSeededFromLenientBaseline`, `cookieCarveOutNeverLowersALenientBaseline`, `fallsBackForBlockWithoutProfile`, `givesMinimalRouteConcreteLimits`, `letsDeclaredRouteProfileWin`, `roundTripsPresetThroughTheSeededBuilder` | same | D1 |
| isolated-fork-tests | `GatewayEdgeRouteTest.tripwiresOnSecurityConfigurationComponentDrift` | 30 components, 29 pinned | D1: count 30 |
| isolated-fork-tests | `GatewayEdgeRouteBffWiringTest.shouldReachAMatrixParameterPathOnlyWithTheSemicolonEncoded` [2], [3] | `%3B` now refused under `strict` | D2: rows changed as the spec names |

`quarkus-fork-tests`: 187 run, 0 failed on the bare upgrade.

## Hypotheses

1. Bare-upgrade failures are the predicted ones — **confirmed, with six more**: the spec predicted the seeded-builder
   failures less completely; seven `GatewayEdgeRouteTest` cases fail for the one dropped component.
2. `de.cuioss.http.client` is used in tests only — **confirmed**: `RetryingJwksLoaderTest.java:49`,
   `arch/EgressTlsPostureArchTest.java:39`; no main use.
3. No statement of the old behaviour outside the named pages — **confirmed** by search of `doc/`, `README.adoc` and
   the sources. `SecurityProfile.java:41` ("since cui-http 3.3") is history and still true.

## Findings

- **Spec premise corrected.** The spec says the forward header lists compare the exact name. `forward.headers_deny`
  already folds the separator; `headers_allow` compares the name as written, case aside. The documentation says that.
- **Post-route refusal status.** A `strict` route on a `lenient` gateway answers the uniform `404` on the default
  edge and `400` only with `uniform_not_found: false`. Both are tested.
- **A dot segment with a parameter** (`.;x`, `..%3Bx`) passed `LocationPathReview` under ADMIT; cui-http 3.4 refuses
  only the two-dot form. The review now refuses both under either policy (found by the security review).
- **`allowed_paths` runs before the route's re-run** (`ThoroughChecksStage.process`), so on a `lenient` gateway such a
  refusal is not counted as `MATRIX_PARAMETER_DETECTED`. Documented (found by CodeRabbit).
- **Local integration-test build killed** (native-image exit 137): the machine had 15 GB with 9 GB in use and swap
  full. `--no-parallel` was set. CI is the evidence.
- **Gate churn.** `verify -Ppre-commit` removed one blank line in 483 files the branch does not own, twice;
  reverted both times. Three real rewrites of the branch's own files were kept (`2a237eea`).
- `sonar read_open_issues` answered `undecidable` (`head_revision_unavailable`) on the first head while the analysis
  existed; `sonar_rest search` listed the findings. At the final head it answered `confirmed`.

## Decisions taken without asking

- Changed expectation beyond the spec's list: `ReservedPathRulesTest` now expects "would not reliably answer at the
  configured path" instead of "would never be answered", which is false on a `lenient` gateway. The `catalog.entry`
  boot message gained "or to a path this gateway does not answer"; its pinned prefix is unchanged.
- `PendingAuthorizationRecord.sameOrigin` and five BFF constructors gained a policy parameter; `ReturnTargetScopes`
  lost its own `;` check.
- GW-01 stays `PARTIAL` in the threat model, with the accepted residual risk under `lenient` stated.
- Declined three review-body findings (derive the component copy; derive two test matrices from an enum), accepted
  by the reviewer. Two ADR findings were first declined with a wrong statement of mine about the ADR practice, then
  corrected and fixed as amendments (`bfece843`).
- **Commits no reviewer saw in a full review:** CodeRabbit reviewed `2a237eea`. `60d0ce4a` (docs) and `bb162bf6`
  (two Sonar fixes, one `@EnumSource`) it read while answering the threads ("I checked head `bb162bf6`").
  `bfece843` (the two ADR amendments) no reviewer saw; its CodeRabbit check was skipped. Merged on
  `review_complete_after_handling`.
- Two fresh agents reviewed before the pull request opened (code review, security); the security agent read the
  fix commit `cce9cc01` again and found nothing.
- Sourcery did not review (monthly allowance used up); optional.

## Questions asked

None.

## Residue

- **CodeRabbit learning to delete.** My wrong reply produced a stored learning for `doc/adr/**` ("keep each ADR as
  the statement of the current decision and use Git for history"). Two undo requests in the pull request were not
  confirmed by the time of the merge. Delete it in the CodeRabbit app if it is still there.
- **Follow-up: absolute `redirect` location on the gateway's own origin.** With `allow_external: true` the path of an
  absolute location is not reviewed, so `https://<gateway>/app;x` passes the boot on a `strict` gateway and the
  request it causes is refused. Predates this plan, fails closed, now documented.
- **For PLAN-09:** the route re-run in `ThoroughChecksStage` validates the decoded canonical path as wire form
  (`validate` instead of cui-http 3.4's `validateDecodedPath`). Safe for `;`; on a `lenient` gateway a `strict`
  route may refuse a legitimate decoded `%`, space or non-ASCII.
- `GatewayEdgeRouteTest.roundTripsPresetThroughTheSeededBuilder` round-trips `STRICT` and `LENIENT`, not `PARANOID`
  (reviewer's note; predates the plan).
- The reason text "a dot-segment is normalized away by clients" is now also given for `.;x`, which an upstream
  resolves rather than a client. Value-free; wording only.
- The runs of the merge commit on `main` were still in progress when this was written; their result is reported to
  the user.
