# Step 2 — Confirm the tree and the pull-request queue are clean

> Part of the [release skill](../SKILL.md). Read its [guarded-block conventions](../SKILL.md#guarded-block-conventions) before running any block here.

```bash
gh pr list --repo cuioss/API-Sheriff --state open --json number,title,isDraft
```

The expected count differs by path, and the difference is exact:

- **Path B (dispatch)** — **zero** open PRs.
- **Path A (version-bump merge)** — **exactly one** open PR: the `chore/release_${RELEASE_VERSION}` PR from
  Step 1c, and nothing else. It is open by construction; every *other* open PR is the same hazard it
  is on Path B.
- **Any other open PR, on either path** → these would normally merge before a release. Surface the
  list and **ask the user** whether to proceed or wait. Do not silently ignore them.

```bash
git status --porcelain
git fetch origin main
git rev-parse HEAD origin/main
```

The working tree must be clean. On Path B, `HEAD` must equal `origin/main`. On Path A you are on the
`chore/release_${RELEASE_VERSION}` branch, so `HEAD` is the PR head — what must be true there is that the
branch is **up to date with `origin/main`** (`git merge-base --is-ancestor origin/main HEAD`), so the
commit the queue produces is the `origin/main` the rest of this step gates on plus the version bump
and nothing else.
