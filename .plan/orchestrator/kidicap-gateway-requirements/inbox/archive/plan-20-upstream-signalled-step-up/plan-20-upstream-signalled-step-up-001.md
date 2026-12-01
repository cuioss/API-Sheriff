envelope_version=1
sender_type=plan
sender_id=plan-20-upstream-signalled-step-up
epic=kidicap-gateway-requirements
kind=landing
created=2026-12-01T18:57:18Z

## What landed

plan-20-upstream-signalled-step-up shipped as #676 (merged), squash-merged through the merge queue as 52e895a1.

```landing-facts
schema=landing-facts/1
plan_id=plan-20-upstream-signalled-step-up
epic=kidicap-gateway-requirements
pr=#676
merge_state=merged
cleanup_owed=false
deliverables_total=10
deliverables_done=10
total_tokens=82537373
total_wall_seconds=446193.0
harness=claude
model=claude-sonnet-5-5
effort=low
plugin_version=0.1.2184
executor_version=0.1.2184
steps=finalize-step-sync-baseline:done,finalize-step-simplify:done,functional-review:done,code-review:done,architecture-refresh:done,pre-push-quality-gate:done,push:done,create-pr:done,ci-verify:done,automatic-review:done,sonar-roundtrip:done,branch-cleanup:done,finalize-step-preference-emitter:done,record-metrics:done,finalize-step-print-phase-breakdown:done
unresolved_review_threads=0
review_body_findings_total=5
review_body_findings_handled=5
sonar_open_new_issues=0
step.branch-cleanup.merge_mechanism=merge_queue
step.branch-cleanup.head_binding_waived=code-review,finalize-step-simplify,functional-review
```

## Residue

- **The merge passed on three operator re-fire waivers.** `code-review`, `functional-review` and `finalize-step-simplify` were last validated at 3659f798, 3659f798 and 6134ca1d; the merge head was 92256bbe. The operator waived each re-fire (recorded at the candidate head through the operator close of `automatic-review`), because the later commits were the reviewers' own advisory fixes, the gate's assertEquals swaps, and a Sonar and documentation round. Nothing was re-reviewed at 92256bbe.
- **CodeRabbit never reviewed the merged head.** It reviewed 41b4ae00, then auto-paused with its hourly allowance used. The operator chose to merge on that review rather than request one for 92256bbe. Sonar (0 new-code issues, gate OK) and CI (including the integration tests) were green at 92256bbe.
- **Nine removed-assertion rows were accepted by the operator** across the reviews (StepUpCoordinatorTest, ReservedPathRegistryTest, SessionAuthenticationStageScopeEnforcementTest, ConfigLoaderTest, ConfigModelContractTest, GatewayCookieContractTest, SessionWideningTest, BindingCookieCodecTest, GatewayEdgeRouteTest); the reviewers found no lost control in any of them.
- **Scope grew during finalize.** Beyond the plan's ten deliverables the fix rounds added: the callback and logout-return URI boot rules (refusing a URI that registers no path or whose raw path carries an encoded `/` or `\`), and a per-flow binding of the callback, so a browser holds up to four binding cookies (`__Host-sheriff-binding`, `-1` to `-3`) and concurrent step-ups and logins no longer fail each other. The cookie-mode `Cookie` header headroom grew from 512 to 722 bytes with it, and `oidc.session.cookie_name` refuses all four names.
- **TASK-30 stopped on its stop rule and stays blocked.** A scope widening keeps no live `acr`: every session merge takes the new ID token's `acr`, because the loop guard compares the stored `acr`. The operator kept the code and the documentation was corrected instead (finding b4b51b, taken into account).
- **Documented limits, not defects.** A fifth flow in flight replaces the first binding slot's proof, and two starts sent before either answer reaches the browser share a slot; in server mode two step-ups whose callbacks overlap can refuse the later one (the session cookie is re-issued on a merge; the plan's decision forbids changing it). Each displaced or refused step-up gets a bare `403` and starting it again completes. A login or navigation refusal after the record is consumed clears no slot, so a spent proof counts toward the four until its cookie expires.
- **Not run before the merge:** the Playwright suite (`demo-client`) and the post-merge performance benchmark, which was still in progress when the plan finished; the main-branch build for the merge commit is the orchestrator's to verify.
- **Measurement note.** `unresolved_review_threads` is 0 resolvable threads at the merge gate; eleven review-body and issue-comment rows carry no thread and cannot be resolved.
