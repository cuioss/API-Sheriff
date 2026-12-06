# Image facts: version, tags and package visibility

> Part of the [release skill](../SKILL.md).

## The image version is the Maven version

The image is a packaging of the same released source tree, not a separately versioned product, so
`ghcr.io/cuioss/api-sheriff:<version>` carries the Maven version **verbatim**. An operator who knows
the Maven version must be able to derive the image reference without a mapping table.

**This is a checked fact rather than a convention.** Each `publish-image` leg checks out the
release tag the Maven release pushed, reads `current-version` from `.github/project.yml` with the
same pinned action the release job used, and asserts the checked-out `project.version` equals it
(step `Assert the checked-out project version matches the released version`). A mismatch fails that
leg — and with it the release — **before its image is built or pushed to GHCR**.


## Container image tags

Every release publishes exactly **two** release tags, both naming the **same image index** — one
digest listing exactly two platform images, `linux/amd64` and `linux/arm64`, each pointing at the
digest its own leg tested.

- **`ghcr.io/cuioss/api-sheriff:<version>`** — the human-facing release reference. `<version>` is
  the Maven version, verbatim.
- **`ghcr.io/cuioss/api-sheriff:sha-<commit>`** — **provenance, not immutability.** `<commit>` is
  the **full 40-character SHA of the commit the release tag points at** — the `release:prepare`
  commit whose poms carry the released version — and **not** the `main` HEAD the release was cut
  from.

**The `leg-<commit>-amd64` / `leg-<commit>-arm64` tags are NOT release tags.** Each leg pushes its
platform image under one before the index exists; they stay on the two platform images afterwards
and accumulate, one pair per release. The join likewise pushes the index under
`leg-<commit>-index` before it is signed, and that candidate tag stays on the index afterwards — also
not a release tag. Never count them as release tags in Step 8, and never point
anyone at them.

**Neither release tag is a deployment pin.** Only `ghcr.io/cuioss/api-sheriff@sha256:...` is
immutable — the index digest or a platform digest. That is exactly why Cosign signs **digests**,
all three of them, rather than either tag.

## One-time action after the first release

A GHCR package created by a `GITHUB_TOKEN` push is **private by default**, and the in-workflow smoke
step pulls with the job's own credentials — **so it cannot detect this**.

**After the first release, open the organisation's package settings and set the `api-sheriff`
package to *public*.** **Public — not *Internal*.** Internal leaves anonymous pulls failing while
every org-member check passes, so it looks done and is not; Step 9 carries the full trap and the
assertion that catches it.

Until that is done, **every check stays green while `docker pull` fails for everyone outside the
organisation.** See Step 9 — for the 0.1.0 cut this is live, not hypothetical.
