# Step 12 — Report

> Part of the [release skill](../SKILL.md). Read its [guarded-block conventions](../SKILL.md#guarded-block-conventions) before running any block here.

Report: the released version; **which path cut it — Path A (version-bump merge) or Path B
(dispatch)**, and on Path A **what the run actually showed** for the `release` job, both
`publish-image` legs and the `join` rather than that the merge happened; the SHA recorded in Step
3(i); the release URL; the resolved index digest and both platform digests, with the three
signatures each verified; confirmation that **exactly one** of each expected artifact exists; the GHCR package's
observed `visibility` (Step 9) — the field verbatim, `public` / `internal` / `private`, or `unreadable
(HTTP 403, no read:packages)` together with the anonymous token probe and the anonymous pull, never a
bare "done", since `internal` is exactly the outcome that reads as done and is not; which
version-bearing examples (Step 10) were updated, or that they were **checked and already correct**;
the Step 11a regrounding — per document the counts kept / reworded / removed / corrected, the documents the
walk did not cover, and the PR (or that the step was skipped, and why);
the `reactor=… example=…` line from the Step 7a `build-parent/example/pom.xml` parity check and the
PR that landed it, so the bump is reported as a *value*, not as a tick; the Keycloak version the
release was verified against (`KEYCLOAK_VERSION` from Step 11, with `KEYCLOAK_PREV`); the image-pin
check's result at Step 3(vii), including every `HELD:` line, and the repin PR if Step 0 needed one; how many dependency PRs were collapsed or removed while
reformatting the notes; **the Step 4a dry run** (run id, the ref it was dispatched from, its result — or the user's
waiver of it); **whether a temporary `.trivyignore` was used**, the PR that removed it, and — stated as an open
item — that **the next release fails the image scan until the base image is re-pinned**; the pull requests the release left
open on purpose (an unmerged Dependabot PR the user chose to leave) and why; and the leftovers under
`.plan/temp/` (large binaries, scratch worktrees) that the operator may delete.

State plainly which image checks were made **anonymously** and which were authenticated. An
authenticated check is not evidence about outside consumers, and on an `internal` package every
authenticated check passes.
