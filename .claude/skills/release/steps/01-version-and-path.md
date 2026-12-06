# Step 1 — Determine the version, choose the path, and prepare (do NOT merge yet)

> Part of the [release skill](../SKILL.md). Read its [guarded-block conventions](../SKILL.md#guarded-block-conventions) before running any block here.

Read the release block in `.github/project.yml`:

- `release.current-version` — the version that will be released
- `release.next-version` — the following development version

**`current-version` is what the release publishes.** The `release` job, both `publish-image` legs
and the `join` read it; each leg's version-identity assertion compares it against the checked-out
`project.version`.

## 1a — Derive every version once, from `.github/project.yml`

`.github/project.yml` is the source of truth for **every** version this runbook touches. Derive
them into shell variables **once** and thread those variables verbatim through the branch name,
commit subject, PR title and body, the tag check and the release notes. **Never hand-substitute a
literal `<version>` placeholder**, and never take the number from a git tag, a previous GitHub
release, or your memory of the last cycle.

> **This repository's semantics, which are NOT TokenSheriff's — read before copying anything
> across.** Here `release.current-version` is *the version the cut publishes*: the `release` job and
> both image jobs read it, and Path A bumps it **to** the version being released.
> TokenSheriff's skill instead treats `current-version` as the *last released* version and derives
> the release from `next-version`. **Do not port that derivation.** The two repos genuinely differ,
> and the evidence is in this repo's own history: commit `f3b9ed6` (*"declare version 0.1.1"*) moved
> `current-version` `0.1.0 → 0.1.1` and **left `next-version` untouched at `0.2.0-SNAPSHOT`** — so
> `next-version` here has been stale across a release and cannot be trusted as the input.

```bash
eval "$(python3 -c '
import pathlib, re
text = pathlib.Path(".github/project.yml").read_text()
def field(key):
    m = re.search(r"^\s*" + key + r":\s*(\S+)\s*$", text, re.M)
    if not m:
        raise SystemExit(key + " not found in .github/project.yml")
    return m.group(1)
print("PREV_VERSION=" + field("current-version"))
print("DECLARED_NEXT=" + field("next-version"))
')"
echo "declared: current=$PREV_VERSION next=$DECLARED_NEXT"
```

`PREV_VERSION` must be captured **before** the Step 1c edit — once `current-version` is bumped the
previous release is no longer recoverable from the file, and the release notes' `**Full Changelog**`
compare range needs it.

**Now read the reactor version as the POM's own `<version>`, not by grepping the file:**

```bash
POM_VERSION=$(python3 -c "import xml.etree.ElementTree as ET; ns={'m':'http://maven.apache.org/POM/4.0.0'}; print(ET.parse('pom.xml').getroot().find('m:version',ns).text.strip())")
echo "pom.xml reactor version: $POM_VERSION"
```

> **A parse of the root element is used deliberately instead of a grep.** The **first** `<version>` in
> `pom.xml` is the *parent's* (`cui-quarkus-parent`); the reactor version is the one following
> `</parent>`. A first-match grep picks the parent and reports a mismatch that is not there.
> `find('m:version')` selects the *direct child* of `<project>` and never descends into `<parent>`, which
> removes that trap by construction rather than warning about it. (The build executor is for builds;
> `CLAUDE.md` forbids hard-coding `./mvnw`, and this needs no build.)

> **Do NOT hand-edit `project.version` in `pom.xml`.** It would collide with the release plugin and
> break the version-identity assertion in the `Assert the checked-out project version matches the
> released version` step.

**Set `RELEASE_VERSION` and `NEXT_VERSION` explicitly, and confirm both with the user.** The usual
shape is `RELEASE_VERSION` = `$POM_VERSION` with `-SNAPSHOT` stripped — the trunk is already floating
on the line being cut:

```bash
RELEASE_VERSION="${POM_VERSION%-SNAPSHOT}"
# NEXT_VERSION is a DECISION, not a derivation - see below.
echo "$PREV_VERSION -> $RELEASE_VERSION (then NEXT_VERSION=?)"
```

When the version to release is **not** the one the trunk floats on — a replacement patch version after a
release that published no image ([references/partial-release.md](../references/partial-release.md)), or a
deliberate skip — set `RELEASE_VERSION` to the confirmed value instead of deriving it, and let the
assertion below stop you until the trunk is realigned.

⛔ **The trunk must float on the version being cut.** `release:prepare` turns `X-SNAPSHOT` into `X`, and
each image leg checks out *that tag* and runs the suite there, where
`BuildParentContractTest.exampleParentVersionTracksReactor` accepts the non-reactor example POM at
exactly `X` or at `X-SNAPSHOT` and at nothing else. A trunk on any other version fails that test **at the
tag — after the jars are published**, which is the most expensive place to learn it (it was the first
thing found when the 0.2.6 replacement was planned on a `0.3.0-SNAPSHOT` trunk).

```bash
RELEASE_VERSION='<the confirmed version>'   # this block is its own shell
POM_VERSION=$(python3 -c "import xml.etree.ElementTree as ET; ns={'m':'http://maven.apache.org/POM/4.0.0'}; print(ET.parse('pom.xml').getroot().find('m:version',ns).text.strip())")
test "$POM_VERSION" = "${RELEASE_VERSION}-SNAPSHOT" \
  || { echo "STOP: the trunk is on ${POM_VERSION}, not ${RELEASE_VERSION}-SNAPSHOT - realign it first" >&2; exit 1; }
echo "OK: the trunk floats on ${RELEASE_VERSION}-SNAPSHOT"
```

**Realigning the trunk — its own PR, merged and green before the version-bump PR is prepared:**

1. List the POM sites: `git grep -l -F "<version>${POM_VERSION}</version>" -- '*pom.xml'`. Expect exactly
   the root POM, every reactor module (its own `<version>` or its `<parent><version>`) and
   `build-parent/example/pom.xml`; any other hit is not a reactor version — read it.
2. Replace that literal with `${RELEASE_VERSION}-SNAPSHOT` in each, and in the three SNAPSHOT sites of
   `doc/user/downstream-parent.adoc` (Step 7a names them). **Read the diff:** every changed line is one
   version literal and nothing else.
3. Run the full Pre-Commit Process of `CLAUDE.md` (it touches `pom.xml`), then the parity check of
   Step 3(vi) and the assertion above.
4. This PR changes **no** `.github/project.yml`, so it cuts nothing. It is a normal PR: review bots, every
   thread answered, merged through the queue, `main` green — and only then Step 1c. The 0.2.6 cut carried
   this in the same PR as the remedy for the failed image lane.

⛔ **`NEXT_VERSION` is a decision and has no safe default here.** Because `next-version` went stale
across the 0.1.1 cut it cannot be believed, and the choice — next patch (`X.Y.(Z+1)-SNAPSHOT`) or
next minor (`X.(Y+1).0-SNAPSHOT`) — changes what the trunk floats on afterwards.

**Put both numbers to the user with `AskUserQuestion` before opening the version-bump PR** — the
version being cut *and* the resulting `next-version`. On Path A that PR's merge **is** the release,
so there is no later point at which to reconsider. State the determined pair and proceed only once
it is confirmed.

## 1b — Choose the path

| what you find | the path |
|---|---|
| `current-version` **already** declares the version you intend to release | **Path B — `workflow_dispatch`.** There is nothing to bump, so the merge path cannot fire: with the declared version unchanged, the central guard refuses by design. Go to Step 2. |
| `current-version` **must change** to the version you intend to release | **Path A — the version-bump merge.** Prepare the PR below, then go to Step 2. **The merge itself happens in Step 5, after Steps 2–4.** |

## 1c — Path A only: prepare the version-bump PR, and do not merge it

Uses the variables exported in 1a verbatim — no placeholder is hand-substituted anywhere below.

```bash
git checkout -b "chore/release_${RELEASE_VERSION}"
# edit .github/project.yml: current-version -> ${RELEASE_VERSION}, next-version -> ${NEXT_VERSION}
git add .github/project.yml
git commit -m "chore(release): declare version ${RELEASE_VERSION}"
git push -u origin "chore/release_${RELEASE_VERSION}"

# Ensure the label exists before it is used; harmless and idempotent when it already does.
gh label create skip-bot-review --repo cuioss/API-Sheriff \
  --description "Skip automated bot review" --color ededed 2>/dev/null || true

gh pr create --repo cuioss/API-Sheriff --base main \
  --label "skip-bot-review" \
  --title "chore(release): declare version ${RELEASE_VERSION}" \
  --body "Declare \`current-version\` \`${RELEASE_VERSION}\`, \`next-version\` \`${NEXT_VERSION}\`.

**MERGING THIS PR CUTS THE RELEASE.** The central version-changed guard sees \`current-version\` move
with no \`${RELEASE_VERSION}\` tag present, so the merge publishes the jars to Maven Central and the
container image to GHCR. Do NOT merge until the release runbook (\`.claude/skills/release/SKILL.md\`)
Steps 2-4a have passed."
```

> **The body is double-quoted here so `${RELEASE_VERSION}` and `${NEXT_VERSION}` expand, which means
> every backtick inside it MUST be backslash-escaped.** In a double-quoted shell string an unescaped
> backtick opens a command substitution: the body would silently lose the literal and the shell would
> run whatever sat between the backticks. The earlier single-quoted form avoided that by forbidding
> expansion altogether — this form buys variable threading and pays for it with the escapes. **Keep
> both halves of the trade in mind when editing this block.**

> **`skip-bot-review` matches the other cuioss release skills.** The version-bump PR is mechanical —
> a two-line change to `.github/project.yml` — so a bot review adds nothing and costs a review cycle
> on the one PR whose merge is irrevocable. ⚠ **This label skips the *bot* review only. It does not
> skip CI, and it does not skip Steps 2-4a**, which are what actually gate the cut. **It belongs on this
> PR alone**: every other PR a release produces goes through the bots, and Sourcery still comments on
> a labelled PR now and then — answer and resolve what it raises
> ([references/operator-mechanics.md](../references/operator-mechanics.md)).

> **THIS PR IS THE RELEASE. Do not merge it here.** Steps 2, 3, 4 and 4a are the pre-cut safety
> assertions and the rehearsal, and on Path A they exist to gate *this merge* — the Trivy posture, the tag-absence
> check, the green-`main` gate and the quiesced queue all belong **before** the publishing act, not
> after it. Merging now would run every one of them on an irrevocable release that has already
> happened.
