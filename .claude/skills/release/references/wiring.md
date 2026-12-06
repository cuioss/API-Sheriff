# How the release is wired — READ THIS FIRST

> Part of the [release skill](../SKILL.md).

`.github/workflows/release.yml` carries **two triggers, and there are exactly two release paths**:

```yaml
on:
  workflow_dispatch:
    inputs:
      dry_run:        # boolean, default false - a rehearsal of the image lane that cuts no release
  pull_request:
    types: [closed]
    branches: [main]
    paths: ['.github/project.yml']
```

The `dry_run` input does not add a third release path: the `release` job refuses a dry-run dispatch
on every ref, so a dry run publishes nothing to Maven Central and writes no release tag. It is the
rehearsal described in `doc/development/release-process.adoc` § *Proving the image lane with a dry
run*. **A release dispatch never sets it.**

| Path | When it fires | Role |
|---|---|---|
| **Merge of a version bump** — a `pull_request` closed with `merged == true`, base `main`, touching `.github/project.yml` | only when the **central guard** inside the pinned `cuioss-organization` reusable workflow sees `release.current-version` actually changed between the merge commit and its first parent, **and** no tag for that version already exists | the ordinary way a release is cut |
| **`workflow_dispatch`** | whenever dispatched **from `main`** — the `release` job's `if:` confines the dispatch path to `refs/heads/main` and refuses a `dry_run` dispatch on every ref, and nothing else gates it, which includes re-releasing an unchanged version | the deliberate fallback: recover a failed lane, or cut a version whose declaration already landed |

**State them as a pair.** An operator whose merge did *not* cut a release needs to know which
mechanism decided that before reaching for the other path — Step 5 *Path A* carries that diagnosis.

## The merge of a `.github/project.yml` version bump IS the release

**Merging `current-version: X → Y` with no `Y` tag present publishes** — jars to Maven Central and
the container image to GHCR, at merge time. Every safety assertion in this runbook therefore has to
happen **before** that merge, not after it. That is what Step 1 and Steps 2–4a are ordered around.

## The `paths:` filter is a prefilter, never the decision

`.github/project.yml` carries non-release sections (`maven-build`, `sonar`, `pages`,
`github-automation`, and that list is open), so a merge *arriving* at the workflow proves nothing
about the version. **The central guard decides.** A merge that reaches the workflow and cuts no
release is the guard working, not the guard failing.

## The incident this trigger caused once, and what changed

The trigger above is the same *shape* that fired for real on *2026-07-12*: a merged pull request
touching `.github/project.yml` cut a genuine Maven Central release, publishing
`de.cuioss.sheriff.api:*:1.0.0` from a project still in pre-1.0 development. Maven Central releases
are immutable — a published GA coordinate cannot be withdrawn, only superseded. The `1.0.0` GA was
abandoned, relocation stubs were published at `1.0.1`, the coordinates moved to
`de.cuioss.sheriff.gateway`, and the version line restarted at `0.1.0-SNAPSHOT`.

**What changed is the location of the decision, not the forgiveness of the trigger.** The 2026-07-12
trigger fired on *merged-ness* — every merge touching the file was a publication. The pinned
`cuioss-organization` workflow now owns the version-changed decision, which is precisely the
discrimination that trigger lacked. It is **consumed** here and **never re-implemented locally**:
both image jobs, `publish-image` and `join`, key off `needs.release.outputs.released-version != ''`,
which is the guard's own verdict surfaced. The decision is recorded in **ADR-0035** (`doc/adr/`), which `release.yml`'s header
references and which supersedes ADR-0034; read it there for the reasoning. This section remains the
narrative account of the 2026-07-12 incident.

Consequently:

- **The `pull_request` trigger is permitted only in its guarded form** — the `merged == true` job
  gate, the `branches: [main]` base filter, and the centrally-owned version-changed guard, all
  present together. A trigger of this shape without the central guard is the 2026-07-12 defect.
- **Never re-derive "the version changed" in this repository.** A missing or broken central guard is
  a block to report, never something to substitute locally.
- A change that removes or weakens an event-driven trigger must merge **on its own**, before any
  change that would fire that trigger — for a `pull_request` event GitHub evaluates the workflow
  definition **from the base branch**. `doc/development/release-process.adoc` records that rule; do
  not restate it from memory.

## The guard has been observed both firing and refusing — read this before cutting

**The merge path has cut exactly one release.** `0.1.1` was cut on 2026-08-07 by merging the
version-bump PR (#186): its signing certificate carries `github_workflow_trigger = pull_request` at
`github_workflow_sha = f3b9ed6`, the merge commit. The central version-changed guard has therefore
been observed **firing** on a real version change. The `0.1.0` cut before it went out by
`workflow_dispatch`, the *unconditional* path, which exercises no discrimination at all.

**The guard has also been observed REFUSING.** Release run `31256991225` followed a merge that
touched `.github/project.yml` without moving the declared version: `release / guard` succeeded, its
log reads `Release guard: SKIP — release.current-version unchanged at 0.1.1`, and every job after it
skipped. The guard names the condition that refused in that `release / guard` line (and in the job
summary) — `unchanged at <version>`, or `changed to <version>, but a tag for <version> already
exists`. It checks the version first, so an `unchanged` line says nothing about the tag. What the run
does **not** show is that the guard can tell a moved version from an unmoved one on a merge that
should publish; that rests on the `0.1.1` cut above. The control and its limits are recorded in
`doc/development/release-process.adoc` § *What that control proves, and what it does not*.

Neither observation is a reason to stop reading runs. **Read the run** rather than assume it: after
the merge, open the `Release` run and observe what the `release`, `publish-image` and `join` jobs
actually did (Step 5, *Path A*), instead of inferring the outcome from the merge having happened.

## What one release run produces — on either path

| job | publishes |
|---|---|
| `release` (job `release` in `release.yml`) — `uses: reusable-maven-release.yml` | Maven artifacts to Maven Central; the SCM tag; the GitHub release |
| `publish-image` (job `publish-image` in `release.yml`) — local, `needs: [release]`, a matrix of **two legs**: `linux/amd64` on `ubuntu-24.04` and `linux/arm64` on `ubuntu-24.04-arm` — both labels pinned, never `-latest` (Step 3(i), item 5) | per leg: one platform image, built natively and integration-tested on its own architecture, pushed **only** under the leg-local tag `leg-<release-tag sha>-<arch>`, plus that leg's SPDX SBOM (`api-sheriff-<version>-<arch>-sbom.spdx.json`). **No release tag, no signature.** |
| `join` (job `join` in `release.yml`) — local, `needs: [release, publish-image]`, runs only when **both** legs succeeded | the image index over exactly the two leg digests, first under the candidate tag `leg-<release-tag sha>-index`; **three** Cosign signatures — the index digest and both platform digests; and only once all three verified, the two release tags `<version>` and `sha-<release-tag sha>` on that index |

A fourth job, `cleanup-dry-run`, runs on a dry run only and publishes nothing; on a release it is
skipped.
