envelope_version=1
sender_type=plan
sender_id=plan-36-closing-fix-and-cleanup-pass
epic=kidicap-gateway-requirements
kind=landing
created=2026-12-04T07:58:54Z

## What landed

plan-36-closing-fix-and-cleanup-pass shipped as #683 (merged, 13ab3cbb), preceded by part 1 as #684 (merged, 93a4fc6a).

```landing-facts
schema=landing-facts/1
plan_id=plan-36-closing-fix-and-cleanup-pass
epic=kidicap-gateway-requirements
pr=#683
merge_state=merged
cleanup_owed=false
deliverables_total=11
deliverables_done=11
total_tokens=65683461
total_wall_seconds=216029.0
harness=claude
model=claude-sonnet-5-5
effort=low
plugin_version=0.1.2210
executor_version=0.1.2210
steps=finalize-step-sync-baseline:done,finalize-step-simplify:done,functional-review:skipped,code-review:skipped,architecture-refresh:done,pre-push-quality-gate:done,push:done,create-pr:done,ci-verify:done,automatic-review:done,sonar-roundtrip:done,branch-cleanup:done,finalize-step-preference-emitter:done,record-metrics:done,finalize-step-print-phase-breakdown:done
unresolved_review_threads=0
review_body_findings_total=unknown
review_body_findings_handled=unknown
sonar_open_new_issues=unknown
step.branch-cleanup.merge_mechanism=merge_queue
step.branch-cleanup.head_binding_waived=finalize-step-simplify
step.sonar-roundtrip.acceptance=operator_override
```

## Residue

Operator rulings that shaped the landing:

- The combined change was too large for CodeRabbit (100-file limit), so it was split into #684 (part 1) and #683 (part 2).
- Functional review (11 deliverables) and code review approved the combined change at 3cde6ae2. Neither ran again for the later merge and review-fix commits.
- The final merge rested on CI, CodeRabbit and the SonarCloud gate at 67f6c399. The simplify pass was waived at that head.
- Sonar: one open java:S4449 finding at ConfigProducer.java:264, judged a false positive, was accepted and reached main. Read at 67f6c399 before the merge; the post-merge re-read could not resolve the head, hence unknown above.
- The plan stops at the merge. The post-merge runs (PR-attached benchmark run and the Maven Build run for 13ab3cbb on main, including snapshot deployment) are still to be verified.

Follow-ups to track:

- Add a NOSONAR with rationale for the S4449 finding at ConfigProducer.java:264.
- The access-log parity check in ConfigProducer resolves keys by hand (CodeRabbit note; it fails closed on a new key).
- management.tls.enabled ignores a placeholder value (fails safe, older behaviour).
- EdgeAdmissionTest.admissionRacingTheDrainIsNeverAdmittedAfterTheDrainReturned failed its own sampling control once on Java 27 and dequeued #684.
- TcpPeerGate.Cidr repeats a prefix check.
- A late HTTP/2 body byte during refresh-and-replay is bounded only by the 30 s guard.
- The cookie-size byte figures are not reproducible from the retained log.
- No dedicated security review ran; the security audit step was not part of this plan.
- A critical Dependabot alert is open on main (security/dependabot/6).
- Commit trailers on the feature branch were inconsistent; history was not rewritten.
