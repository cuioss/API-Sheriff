# Step 11 — Reformat the generated release notes

> Part of the [release skill](../SKILL.md). Read its [guarded-block conventions](../SKILL.md#guarded-block-conventions) before running any block here.

The release is created with **auto-generated** notes (a flat `## What's Changed` list). Rewrite them
in place using the house format below.

```bash
mkdir -p .plan/temp
gh release view '<version>' --repo cuioss/API-Sheriff --json body --jq .body > .plan/temp/release-<version>-orig.md
# ...build the reformatted body in .plan/temp/release-<version>.md...
gh release edit '<version>' --repo cuioss/API-Sheriff --notes-file .plan/temp/release-<version>.md
```

**Cross-check coverage BEFORE editing the release.** Extract the `pull/<n>` numbers from both files
and confirm that every original PR is either kept, collapsed into a chain, or intentionally dropped,
and that **no PR appears in the new file that was not in the original**.

> **THE INITIAL RELEASE IS THE ONE EXCEPTION — it gets no changelog at all.** The house format below
> describes what changed *since the previous release*, which for the first cut is meaningless:
> everything is new, so a "changelog" is just the build history. The 0.1.0 notes were deliberately
> rewritten as a short statement of what the project is, what ALPHA means for surface stability, how
> to get the artifact, and where the docs are — the auto-generated 152-PR list was dropped whole.
> Apply the per-theme rules below to **every subsequent** release; do not reconstruct a PR list for a
> first release just because the generator emitted one.

## Derive the Keycloak version the release was verified against

The integration suites and the compose sample run against the Keycloak image pinned in
`integration-tests/docker-compose.yml` and `deployment/compose-sample/docker-compose.yml`, so those
two pins — not a document, not memory — name the Keycloak version a release was verified against.
Read them from the **release tag** with `git show "<ref>:<file>"`, never from the working tree,
which may already carry a later bump.

The previous release is read from the generated notes' trailing
`**Full Changelog**: …/compare/<prev>...<version>` line, **not** from Step 1a's `PREV_VERSION`. On
Path B `current-version` already declares the released version, so `PREV_VERSION` equals
`RELEASE_VERSION` there; the compare line is computed by GitHub on either path. Run the block after
the original notes were saved above; `RELEASE_VERSION` comes from the Step 1a echo (tags are bare
versions, e.g. `0.2.4`), and the block re-declares it because each block is its own shell.

```bash
RELEASE_VERSION='<RELEASE_VERSION from the Step 1a echo>'
ORIG_NOTES=".plan/temp/release-${RELEASE_VERSION}-orig.md"

kc_pin() {  # $1 = git ref, $2 = compose file; prints the pinned Keycloak tag
  git show "$1:$2" 2>/dev/null \
    | sed -nE 's#^[[:space:]]*image:[[:space:]]*quay\.io/keycloak/keycloak:([0-9][^@[:space:]]*).*#\1#p'
}
kc_version() {  # $1 = git ref; prints the Keycloak tag pinned in BOTH compose files, or fails
  local it sample
  it=$(kc_pin "$1" integration-tests/docker-compose.yml)
  sample=$(kc_pin "$1" deployment/compose-sample/docker-compose.yml)
  [ -n "$it" ] && [ "$it" = "$sample" ] && echo "$it"
}

[ -f "$ORIG_NOTES" ] || { echo "STOP - ${ORIG_NOTES} missing; save the generated notes first" >&2; exit 1; }
COMPARE=$(tr -d '\r' < "$ORIG_NOTES" | sed -nE 's#^\*\*Full Changelog\*\*:.*/compare/([^[:space:]]+).*#\1#p' | tail -n 1)
PREV_TAG=${COMPARE%%...*}
[ -n "$COMPARE" ] && [ -n "$PREV_TAG" ] && [ "${COMPARE#*...}" = "$RELEASE_VERSION" ] \
  || { echo "STOP - no Full Changelog compare line ending in ${RELEASE_VERSION} in ${ORIG_NOTES}" >&2; exit 1; }
for ref in "$RELEASE_VERSION" "$PREV_TAG"; do
  git rev-parse --verify --quiet "refs/tags/${ref}^{commit}" > /dev/null \
    || { echo "STOP - tag ${ref} is not in this clone; run: git fetch --tags origin" >&2; exit 1; }
done

KEYCLOAK_VERSION=$(kc_version "$RELEASE_VERSION") \
  || { echo "STOP - no single Keycloak pin at ${RELEASE_VERSION}: the two compose files disagree or pin no tag" >&2; exit 1; }
KEYCLOAK_PREV=$(kc_version "$PREV_TAG" || true)
echo "KEYCLOAK_VERSION=${KEYCLOAK_VERSION}"
echo "KEYCLOAK_PREV=${KEYCLOAK_PREV}"
echo "Keycloak: ${KEYCLOAK_VERSION} (previously ${KEYCLOAK_PREV:-unknown})"
```

**Both pins must be equal, or the release STOPs.** A failure here is a stop, never a reason to omit
the line: it means the two compose files disagree or no longer pin a Keycloak tag, and the notes
would otherwise claim a verification they cannot name. The line is never omitted. Tags are bare
versions (`26.8.1`); the `@sha256:` digest is not part of the statement.

`KEYCLOAK_PREV` may be empty: when the previous tag predates the pin or the compose layout (no
`deployment/compose-sample/docker-compose.yml`, as at `relocation-stubs-published` or any pre-0.1.0
ref) the previous version is unknown and the `(previously …)` part is dropped. No release tag hits
that case today — both compose files exist at every tag from `0.1.0` on.

## House format rules (apply exactly)

1. **Three top-level groups, in this order:** `## Quarkus`,
   `## Features & Enhancements`, and `## Dependency Updates`.
2. **Quarkus is the headline** — the Quarkus platform version is the single most
   important fact in a release, so it gets its **own top-level section at the very top**,
   never a bullet buried under dependency updates. Open it with a one-line statement of the
   target version, then the PR line(s):

   ```
   ## Quarkus

   This release targets **Quarkus <new>** (previously <old>).

   Verified against **Keycloak <KEYCLOAK_VERSION>** (previously <KEYCLOAK_PREV>).

   * <PR line(s)>
   ```

   If Quarkus did **not** change in this cycle, state the unchanged version in the same
   one-line form and omit the PR line. Never also list Quarkus under `### Java`.

   The Keycloak line sits directly under the Quarkus statement in **every** release, with the
   values derived above. Drop the `(previously …)` part when the two versions are equal or
   `KEYCLOAK_PREV` is unknown. A Keycloak bump PR is a dependency PR: it is listed under
   `### Infra` (rule 4), never moved into the Quarkus section, and collapsed by library identity
   per rule 5.
3. **Features & Enhancements** — group functional PRs by theme with `###` subheadings:
   - `### API & Code Quality` — also the home for refactor/standards/cleanup recipes, **not** under
     build/tooling
   - `### Security`
   - `### Testing & Standards`
   - `### Documentation`
   - `### Build & CI` — manually-authored CI/build improvements; **not** mechanical dependency bumps

   Add release-specific themes when the cycle has a dominant thread. Adapt headings to the actual
   PRs; omit empty sections.
4. **Dependency Updates** — group by type with `###` subheadings:
   - `### Java` — Java libraries (cui-*, …). **Not** Quarkus — that has its own top
     section (rule 2).
   - `### Infra` — platform/build/CI: build plugins, GitHub Action bumps (harden-runner,
     `actions/*`, claude-code-action), `cui-java-parent`, and cuioss-organization workflow bumps
5. **Collapse by library identity — one line per library, spanning the full range.**
   The unit of collapsing is the *library*, not the PR title. Merge into a single line
   whenever the PRs concern the same library, in all three shapes that occur:
   - **Version chains** — several bumps of one artifact (`A → B → C`) collapse to one line
     spanning `A → C`, carrying the latest PR's author.
   - **The same library in several places** — one library bumped in more than one module or
     directory is **one** line naming them all, not one line each. Those titles differ only
     by that suffix, so do not wait for identical titles before merging.
   - **One upstream release landing as several coordinates** — when a single upstream bump
     arrives as separate PRs against different coordinates (e.g. a version property *and*
     a BOM or parent), that is **one** bump: one line naming the coordinates in parentheses.

   Carry every merged PR's URL onto the surviving line, comma-separated.
6. **Recover versions the title omits.** Dependabot truncates a title to
   `bump <lib> in /<dir>`, with no versions, when several dependencies must move together.
   Never publish a dependency line without a version range: read the PR body, which states
   ``Updates `<lib>` from X to Y``, and use those versions when computing the range:

   ```bash
   gh pr view <n> --repo cuioss/API-Sheriff --json body --jq .body | head -6
   ```
7. **Remove all OpenRewrite bumps and friends** — drop every `rewrite-maven-plugin`,
   `rewrite-migrate-java`, `rewrite-testing-frameworks` and related PR.
8. **Remove internal tooling churn** — drop PRs that only touch dev/build orchestration with no
   user-facing effect: `marshal.json` / plan-marshall config migrations, plan-marshall build wiring,
   internal dev-skill changes, and **the mechanical version-declaration PR itself**.
9. **Preserve each kept PR line** in its original
   `* <title> by @author in <url>` shape. Rules 5 and 6 **override** verbatimness where
   they conflict: rewrite the title's version range to span the collapsed chain, and name
   the several modules or coordinates on the surviving line.
10. **Keep the trailing `**Full Changelog**: ...compare/<prev>...<version>` line.**
11. **Notices go above `## Quarkus`**, as a GitHub alert block, whenever the notes owe the reader a
    warning that the generated list cannot give:

    ```
    > [!IMPORTANT]
    > **<the one-line fact>.** <what it means and where to go>
    ```

    Three occasions have occurred, and each states only what was verified in this release:
    - **This version published no image** (the lane failed after the jars): say so first, name the
      replacement that carries the image and link its release page. Edit it into the abandoned version's
      notes as soon as the failure is known; add the link once the replacement exists. Step 10 never points
      at this version.
    - **This version replaces one that published none**: name what it supersedes and link it; say it is
      the release that publishes the image for the changes since the last version that had one, and for
      which platforms.
    - **Known findings in the image** (a `.trivyignore` was used): the CVE ids, the package with its
      affected and fixed versions, that the release scan ignored exactly these for this release, **why the
      executable is unaffected** — the measurement of `inspect-image-binary.py` for both platforms — and
      that a scanner will still report them on the image. Never softer than the evidence.
12. **A group with nothing in it keeps its heading and says so** in one line
    (`No dependency changes since <prev>.`) rather than disappearing, so a reader can tell *none* from
    *forgotten*. Rule 3 still omits empty *theme* subsections inside `## Features & Enhancements`.

## Verify before publishing (mandatory)

These rules are easy to under-apply: a duplicate survives whenever two PRs touch the same
library under differing titles. After building the notes file and **before**
`gh release edit`, assert that every library appears exactly once:

```bash
grep -oE '(bump|update) [^ ]+ (from|in)' .plan/temp/release-<version>.md \
  | sort | uniq -c | sort -rn | head
```

Every count must be `1`. Any count `>1` is an unmerged duplicate — collapse it per rule
5 and re-run. Also confirm that no dependency line is missing a version range
(rule 6).

When a notice applies (rule 11), assert it is there before publishing — `grep -c '^> \[!IMPORTANT\]'
.plan/temp/release-<version>.md` prints `1` — and that every version and link it names resolves
(`gh release view <other-version> --repo cuioss/API-Sheriff`). A notice that points at a release page that
does not exist is worse than none.

Then assert that the notes carry the Keycloak line exactly as rule 2 builds it from both values
derived above: the `(previously …)` part is present when the two versions differ and dropped when
they are equal or the previous version is unknown. The check compares the whole line, so a wrong previous
version fails it as surely as a wrong current one:

```bash
RELEASE_VERSION='<RELEASE_VERSION from the Step 1a echo>'
KEYCLOAK_VERSION='<KEYCLOAK_VERSION from the derivation echo>'
KEYCLOAK_PREV='<the "previously" value from the derivation echo; it prints unknown when there is none>'
EXPECTED="Verified against **Keycloak ${KEYCLOAK_VERSION}**"
if [ -n "$KEYCLOAK_PREV" ] && [ "$KEYCLOAK_PREV" != "unknown" ] && [ "$KEYCLOAK_PREV" != "$KEYCLOAK_VERSION" ]; then
  EXPECTED="${EXPECTED} (previously ${KEYCLOAK_PREV})"
fi
EXPECTED="${EXPECTED}."
grep -Fxq -- "$EXPECTED" ".plan/temp/release-${RELEASE_VERSION}.md" \
  || { echo "STOP - Keycloak line missing or wrong; expected exactly: ${EXPECTED}" >&2; exit 1; }
```
