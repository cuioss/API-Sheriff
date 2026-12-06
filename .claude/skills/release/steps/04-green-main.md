# Step 4 — Gate on a green `main`

> Part of the [release skill](../SKILL.md). Read its [guarded-block conventions](../SKILL.md#guarded-block-conventions) before running any block here.

The release builds from `main`, so the gate must be bound to **a named commit** — the `origin/main`
SHA you just recorded in (iii) — and not to "the last few runs on the branch". `--branch main
--limit 5` spans several workflows and several commits, and reading it by eye passes a red required
run as readily as a green one.

```bash
PIN_SHA=<the SHA Step 3(vii) echoed>    # re-declare it: this block is its own shell
MAIN_SHA=$(git rev-parse origin/main)   # the SHA from (iii); re-read it, do not retype it
test "$MAIN_SHA" = "$PIN_SHA" \
  || { echo "STOP: origin/main is not the commit the pin check read - restart Step 3" >&2; exit 1; }
echo "$MAIN_SHA"
gh run list --repo cuioss/API-Sheriff --commit "$MAIN_SHA" \
  --json workflowName,event,status,conclusion,databaseId,url
```

**Every required workflow must appear for `$MAIN_SHA` with `status: completed` and
`conclusion: success`.** Three distinct outcomes, and only the first permits a cut:

| What you see for `$MAIN_SHA` | Verdict |
|---|---|
| Each required workflow `completed` / `success` | Green — proceed |
| Any required workflow `failure` / `cancelled` / `timed_out` | Red — **do not cut.** Fix and re-check |
| A required workflow absent, `queued` or `in_progress` | **Not a pass.** An absent run is a check that never ran, not a check that passed — wait for it, or establish why it is legitimately absent |

**Never cut a release on a red `main`, and never on an unproven one.** Fix and re-check.

> **Path A gates one commit further, and it is a commit that does not exist yet.** The dispatch
> builds `$MAIN_SHA` itself; the version-bump merge builds the **merge commit the queue produces**,
> which is `$MAIN_SHA` plus the version bump. So Path A owes **both** legs:
> 1. `$MAIN_SHA` green, exactly as the table above requires — it is the base the merge commit is
>    built on; **and**
> 2. the `chore/release_${RELEASE_VERSION}` PR's own required checks green
>    (`gh pr checks <n> --repo cuioss/API-Sheriff`), plus the merge queue's `merge_group` run green
>    before the entry lands.
>
> Neither substitutes for the other. A green PR on a red base still produces a merge commit nobody
> proved, and a green base says nothing about the bump merged into it.

**Next: [Step 4a](04a-dry-run.md).** A green `main` proves the tree, not the image lane: the scan reads a
database that moved, and the runners are images that move.
