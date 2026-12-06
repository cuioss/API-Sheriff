---
name: release
description: Cut an API Sheriff release along one of exactly two paths — merging a .github/project.yml version bump, which IS the publishing act once the central cuioss-organization version-changed guard lets it through, or a deliberate workflow_dispatch, which fires unconditionally and is the fallback. Moves every container image pin to the latest version first, rehearses the image lane with a dry run before anything irreversible, and covers the pre-cut safety assertions, the non-atomic jars-then-image lane with its recovery and replacement-version path, the post-cut "exactly one of each" verification, the anonymous GHCR pull check, the version-bearing documentation, and the release-notes house format. A modular runbook - this entry plus one file per step.
user-invocable: true
allowed-tools: Bash, Read, Edit, Write
---

# Release Skill — API Sheriff

Cuts an API Sheriff release end to end: confirm the version, move the image pins, re-assert the pre-cut
safety evidence, **rehearse the image lane with a dry run**, **cut the release along one of the two
paths**, wait, verify that **exactly one** release fired, update the version-bearing documentation,
reformat the generated notes, and report.

The GitHub repository is **`cuioss/API-Sheriff`**. Always pass `--repo cuioss/API-Sheriff` to `gh`.

> **How this skill is laid out.** This file is the entry: the wiring in brief, the step index, the
> conventions every guarded block relies on, and the critical rules. **Each step lives in its own file
> under `steps/`; the facts several steps share live under `references/`.** Open the step file when you
> reach the step and read it in full — the index below is a map, not a substitute, and a step worked
> from memory of this page skips the guards that make it safe. Step numbers are stable across the files
> (`Step 3(vii)`, `Step 7a`), so a cross-reference names a step and the index says where it is.

> **Frontmatter shape — a deliberate divergence from the sibling skill, recorded here.**
> The one sibling under `.claude/skills/`, `run-integration-tests`, declares `mode: knowledge`:
> it is reference material you read while doing something else. This skill is the opposite —
> a **procedural runbook that is followed step by step and mutates the world irreversibly**, so it
> takes the `user-invocable: true` + `allowed-tools:` shape instead. The divergence is intentional
> and is not an oversight to "correct" back into line with the sibling.

> **Activation latency (harness surface).** A newly authored `.claude/skills/**` body is not
> discoverable as an invocable skill in the session that wrote it. Whoever cuts the release either
> starts a fresh session or simply **follows this file as a document**. It is written to read
> correctly both ways.

---

## How the release is wired — in brief

`.github/workflows/release.yml` carries **two triggers, and there are exactly two release paths**:

| Path | When it fires | Role |
|---|---|---|
| **A — merge of a version bump**: a `pull_request` closed with `merged == true`, base `main`, touching `.github/project.yml` | only when the **central guard** inside the pinned `cuioss-organization` reusable workflow sees `release.current-version` actually change and no tag for that version exists | the ordinary way a release is cut |
| **B — `workflow_dispatch`** from `main` | whenever dispatched, including a re-release of an unchanged version — nothing central refuses it | the deliberate fallback: recover a lane, or cut a version whose declaration already landed |

A third trigger shape, a `dry_run` dispatch, **cuts no release**: the `release` job refuses it on every
ref, so it rehearses the image lane and publishes nothing (Step 4a).

- **On Path A the merge of the version bump IS the release.** Every safety assertion therefore runs
  **before** that merge, never after it.
- **The central guard decides, not the `paths:` filter.** A merge that reached the workflow and cut no
  release is the guard working. Never re-implement "the version changed" in this repository.
- **The release is not atomic.** Maven Central comes first and is irrevocable; the two image legs and
  the join follow. Plan for the partial outcome before you cut.

The incident that produced this shape (2026-07-12), the observed firing and refusal of the guard, and the
table of what one run produces are in [references/wiring.md](references/wiring.md) — **read it once
before the first cut in a session.** The image facts (version, tags, package visibility) are in
[references/image-lane.md](references/image-lane.md); the recovery paths for a lane that fails after the
jars are out are in [references/partial-release.md](references/partial-release.md).

---

## The steps

Run them in order. The last column marks where the point of no return is.

| Step | File | What it settles | Point of no return |
|---|---|---|---|
| 0 | [steps/00-image-pins.md](steps/00-image-pins.md) | every third-party image pin is the latest, merged to `main` | no |
| 1 | [steps/01-version-and-path.md](steps/01-version-and-path.md) | the versions, that the trunk floats on the release line, the path, and (Path A) the unmerged version-bump PR | no |
| 2 | [steps/02-tree-and-queue.md](steps/02-tree-and-queue.md) | clean tree, expected open-PR set | no |
| 3 | [steps/03-pre-cut-evidence.md](steps/03-pre-cut-evidence.md) | trigger shape, runner pins, single invocation, quiesced queue, no tag, Quarkus alignment, example POM, image pins | no |
| 4 | [steps/04-green-main.md](steps/04-green-main.md) | `main` is green at a named commit | no |
| 4a | [steps/04a-dry-run.md](steps/04a-dry-run.md) | the image lane — runners, base image, scan — works **today** | no — publishes nothing, deletes what it pushed |
| 5 | [steps/05-cut.md](steps/05-cut.md) | the cut: merge (Path A) or dispatch (Path B) | **yes** |
| 6–7 | [steps/06-07-hold-and-wait.md](steps/06-07-hold-and-wait.md) | the merge hold, waiting for the run, classifying a failure | |
| 7a | [steps/07a-trunk-realign.md](steps/07a-trunk-realign.md) | the trunk's example POM follows the new SNAPSHOT; a temporary `.trivyignore` is removed | |
| 8 | [steps/08-verify-exactly-one.md](steps/08-verify-exactly-one.md) | exactly one tag, release, deployment, index digest, three signatures | |
| 9 | [steps/09-package-public.md](steps/09-package-public.md) | the package is public — proven anonymously | |
| 10 | [steps/10-version-bearing-content.md](steps/10-version-bearing-content.md) | every version-bearing file names the new release; the sample is run against it | |
| 11 | [steps/11-release-notes.md](steps/11-release-notes.md) | the notes in house format, with the Keycloak line and any notices | |
| 11a | [steps/11a-reground-status-docs.md](steps/11a-reground-status-docs.md) | every status document (known limitations, open gaps, planned work) states only what is true now — verified against code, no history, nothing implemented | no |
| 12 | [steps/12-report.md](steps/12-report.md) | the report | |

Supporting files:

| File | Use it for |
|---|---|
| [references/wiring.md](references/wiring.md) | why the trigger is shaped as it is; what the guard has been seen to do; what one run produces |
| [references/image-lane.md](references/image-lane.md) | the image version rule, the two release tags, the package-visibility trap |
| [references/partial-release.md](references/partial-release.md) | the lane failed after the jars were published: classify, re-run or replace, the `.trivyignore` variant |
| [references/operator-mechanics.md](references/operator-mechanics.md) | the build executor, the merge queue, review bots, and the `gh`/`docker` quirks that cost time |
| `check-image-pins.py` | Step 0 and Step 3(vii) |
| `check-quarkus-alignment.py` | Step 3(v) |
| `inspect-image-binary.py` | evidence for a `.trivyignore` entry: what a platform image's executable links |

### Which steps a situation needs

- **Ordinary release:** 0 → 12, in order. Step 11a is not release-coupled; skip it only by saying so in the
  report.
- **The image lane failed after the jars were published:** stop at Step 7, classify with
  [references/partial-release.md](references/partial-release.md), then either re-run the one failed job
  or cut a replacement patch version — which is a full pass through 0 → 12 for the new version.
- **A merge that cut nothing:** diagnose in Step 5 before reaching for Path B.

---

## Guarded-block conventions

> **EVERY GUARDED BLOCK IN THE STEP FILES TERMINATES ON FAILURE — run each one as a script, not pasted
> line-by-line into a login shell.** The `STOP` / `ERROR` branches all end in `exit 1` on `stderr`.
> That is the guard mechanism: a message an operator has to notice is not a guard, because the very
> failure mode being guarded against is *continuing anyway*. Run each block through the Bash tool
> (or `bash -c`, or save it and `bash the-block.sh`) so the non-zero status is what stops the
> procedure. Pasting an `exit 1` into an interactive shell would close that shell — which is why
> the blocks are scripts, not paste-ins.
>
> **Each block is its own shell, so shell variables do not carry across blocks.** That is why every
> block that captures a value (`MAIN_SHA`, `PREV_RUN_ID`, `RUN_ID`, the image digests) also `echo`s
> it: the echo is the hand-off. A later block that needs one re-declares it at the top from the
> echoed value. Assuming a variable survived from an earlier block is how `RUN_ID` ends up empty.

Two more conventions hold across every step:

- **A check that did not evaluate is not a pass.** An empty digest, an unreadable field, an unresolvable
  reference, a `404` that is not propagation — each is a stop, reported as such.
- **Name the commit.** A claim about `main`, a workflow or a run that does not name the SHA it was read at
  cannot be checked later. Re-read, do not retype.

---

## Critical rules

- **There are exactly two release paths: the merge of a `.github/project.yml` version bump, and
  `workflow_dispatch`.** The `pull_request` trigger is permitted **only** in its guarded form —
  `types: [closed]` + `branches: [main]` + `paths: ['.github/project.yml']`, ANDed with the
  `merged == true` job gate and with the **centrally-owned** version-changed guard consumed through
  `needs.release.outputs.released-version`. **Never re-implement that guard locally**; a missing or
  broken central guard is a block to report, never one to substitute.
- **Cut only on the latest container image pins.** Step 0 moves them, Step 3(vii) re-asserts them at
  cut time. Exit 1 and exit 2 of `check-image-pins.py` both stop the release.
- **Rehearse the image lane before the cut — Step 4a, every release.** The scan gate reads a
  vulnerability database that moves under an unchanged base image, and the runner images move under an
  unchanged workflow; neither shows up in `main`'s green checks. A dry run is the only way to find out
  before Maven Central has the jars. Only the user can waive it, and the waiver goes in the report.
- **The runner labels in `release.yml` are pinned, never `*-latest`.** Move them together, behind a
  dry run. A floating label turned a working lane into a broken one with no change in the repository.
- **The trunk floats on the line being cut.** `project.version` must be `${RELEASE_VERSION}-SNAPSHOT`
  at the cut, with the example POM equal to it; a trunk that already advanced past the version being
  released is realigned first, in its own PR (Step 1a).
- **On Path A the merge IS the release**, so every pre-cut assertion (Steps 2–4a) runs **before** it.
  Never merge a version bump and then run the safety work.
- **A merge that cut no release is a verdict to read, not a reason to dispatch.** Diagnose which
  mechanism refused — prefilter, `merged == true`, or the central guard — before reaching for Path B.
  A dispatch from `main` faces no central refusal and will publish over an undiagnosed one.
- **Re-assert items (i), (iii) and (iv) at cut time.** They are time-varying and are never inherited
  from a recorded baseline.
- **Dispatch only after re-reading `origin/main`.** Step 5 Path B aborts non-zero unless it still
  equals the `$MAIN_SHA` Step 4 gated on — the dispatch builds `main` as it is *then*, not as it was
  gated.
- **Nothing merges to `main` between the cut and run completion** — the release force-pushes to
  `main` twice as a queue bypass actor. On Path A that window opens at **enqueue**, not at run start.
  This one is unenforced: it is an operator obligation, not a mechanism.
- **Set the GHCR package to *public*, not *internal*, and prove it anonymously.** Assert the
  `visibility` field when the token can read it; when it cannot, say so and rely on the anonymous token
  probe and an anonymous pull. Never `docker logout` to get an anonymous view — that deletes the
  operator's own credentials; use an empty `DOCKER_CONFIG` (Step 9).
- **Update the version-bearing examples (Step 10) after the image is public**, and delete any caveat
  the release has overtaken. `doc/user/container-image.adoc` is exempt — its `<version>` is a
  deliberate placeholder, not a stale pin. Then run the compose sample against the published image.
- **Bump `build-parent/example/pom.xml`'s `<parent><version>` to the trunk's new SNAPSHOT
  immediately after the run completes (Step 7a), in its own PR — never bundled into Step 10.**
  It is not a reactor module, so `release:prepare` walks past it and no plugin in this repository
  updates it. `BuildParentContractTest.adoptingAReleaseIsAParentVersionBump` keeps `main` red from the
  release's version-bump push until the example follows — fix the POM, never the assertion.
- **The release is not atomic.** A green `release` job means the jars are already irrevocable. On an
  image-lane failure, never re-run the whole workflow — and re-run **only the failed image job** (a
  leg, together with any leg `fail-fast` cancelled, or the `join` alone) and only for a *transient*
  failure. A re-run replays the original event context and checks out the release tag, so it
  **cannot** pick up a fix merged to `main`; a cause carried in the tree or the workflow needs a new
  patch version instead. A failed leg leaves no release tag; there is no half release to repair.
- **Never relax the Trivy `severity` or flip `exit-code` to `'0'`** to get a release out. Re-pin the
  base image; only when no fixed base exists, a `.trivyignore` — and then only the user-approved,
  expiring, evidenced, disclosed, removed-after-the-release form in
  [references/partial-release.md](references/partial-release.md).
- **A release that skipped its image says so, in its own notes, the moment it is known** — and the
  replacement release's notes point back at it (Step 11).
- **Verify "exactly one of each", not "it worked"** — one tag, one GitHub release, one Central
  deployment, one index digest (carrying two tags) over exactly `linux/amd64` and `linux/arm64` at
  the matching version, and three verified signatures.
- **`main` is merge-queue gated**, so any `gh pr merge` **enqueues** rather than completing. **Never
  pass `--delete-branch`** — it destroys the queued entry. Poll `origin/main` (or the PR `state`)
  rather than trusting the merge command's immediate output.
- **Only the version-bump PR carries `skip-bot-review`.** It is a two-line mechanical change whose merge
  is the release. Every other PR the release produces — the repin, the trunk realignment, Step 7a, Step
  10 — goes through the review bots like any other, and every thread on it is answered and resolved
  (`references/operator-mechanics.md`). The label skips the bots, never CI and never Steps 2–4a.
- **Never cut on a red `main`**, and never merge a red PR. On Path A gate **both** the base
  `$MAIN_SHA` and the version-bump PR's own checks — neither substitutes for the other.
- **A release's notes never go out without the `Verified against **Keycloak …**` line**, and its
  version is derived from both compose pins at the release tag (Step 11), never typed from memory.
- **Ignore the tag-triggered `benchmark.yml` run** — it fires on `push: tags: ["*"]`, belongs to the
  release rather than to a code change, and its lane is known-flaky.
- **Always pass `--repo cuioss/API-Sheriff`** to `gh`.
- **Temporary files go under `.plan/temp/`.**

## See also

- `doc/development/release-process.adoc` — the canonical process narrative, including the two release
  paths, the guard's role, the dry run (*Proving the image lane with a dry run*), and the rule that *a
  change which removes or weakens an event-driven trigger merges on its own*. **The runbook — not
  `release-process.adoc` — carries the surviving narrative account of the 2026-07-12 incident**
  ([references/wiring.md](references/wiring.md)); ADR-0035 is the decision record. **ADR-0034 is
  superseded by ADR-0035**, which records the guarded-merge-or-dispatch decision and which
  `release.yml`'s header references.
- `.github/workflows/release.yml` — the release workflow, and the authoritative statement of both
  triggers. Its in-file comments carry the guard rationale, the run/skip-vs-value scope split, the runner
  pinning, and the composability, ordering and attestation caveats behind the steps above.
- `doc/user/container-image.adoc` — the operator layer: pulling, running and verifying the image.
