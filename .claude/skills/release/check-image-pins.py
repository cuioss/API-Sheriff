#!/usr/bin/env python3
"""Assert that every third-party container image reference is pinned to the latest version.

Covers the `FROM` lines of every tracked Dockerfile, the `image:` lines of every tracked
`docker-compose*.yml`, digest-pinned image literals in Java sources, the native builder image
(`quarkus.native.builder-image` in a tracked `application.properties`), and the Go module `ARG`
pins of the k6 dashboard build. "Latest" means the newest release tag of the same tag shape
(`1.27-alpine` compares against `<major>.<minor>-alpine` only, so pre-releases and variants
never qualify) together with the digest that tag serves right now.

Exit codes: 0 every pin is current, 1 at least one is stale, 2 could not determine.
An unresolvable reference is never a pass.

`--write` rewrites the stale pins in place. It rewrites references, not prose: version numbers
written out in comments and documents are left for the caller to update.
"""
import argparse
import json
import pathlib
import re
import subprocess
import sys
import time
import urllib.error
import urllib.request

# Images this repository builds itself. Anything else must resolve against a registry.
LOCAL_IMAGES = {"api-sheriff"}

# Tags that must not move to a newer version; their digest is still refreshed.
HELD_TAGS = {
    "eclipse-temurin": ("25-jre", "follows the Java release the project compiles for"),
    "quay.io/quarkus/ubi9-quarkus-mandrel-builder-image": (
        "jdk-25", "follows the Java release the project compiles for"),
}

# Compose variables that name an image this repository builds itself.
LOCAL_IMAGE_VARIABLES = {"${API_SHERIFF_IMAGE}"}

# ARG that must carry the same version as an image tag, as `v<tag>`.
VERSION_PARITY_ARGS = {"K6_VERSION": "grafana/k6"}

ATTEMPTS = 3
DOCKER_HUB = "registry-1.docker.io"
TOKEN_URLS = {
    DOCKER_HUB: "https://auth.docker.io/token?service=registry.docker.io&scope=repository:{}:pull",
    "ghcr.io": "https://ghcr.io/token?scope=repository:{}:pull",
    "quay.io": "https://quay.io/v2/auth?service=quay.io&scope=repository:{}:pull",
}
ACCEPT = ", ".join([
    "application/vnd.oci.image.index.v1+json",
    "application/vnd.docker.distribution.manifest.list.v2+json",
])

REFERENCE = r"(?P<name>[a-z0-9][a-z0-9._/-]*):(?P<tag>[A-Za-z0-9._-]+)(?:@sha256:(?P<digest>[0-9a-f]{64}))?"
FROM_ARGUMENTS = re.compile(r"(?i)^FROM\s+(?:--\S+\s+)*(?P<ref>\S+)(?:\s+AS\s+(?P<stage>\S+))?\s*$")
# `COPY --from=<ref>` and `RUN --mount=...,from=<ref>` name a stage or an image.
SOURCE_REFERENCE = re.compile(r"(?:--from=|--mount=\S*?\bfrom=)(?P<ref>[^\s,]+)")
IMAGE_LINE = re.compile(r"^\s*image:\s*[\"']?(?P<ref>[^\"'\s#]+)")
GO_PATH = r"[a-z0-9.-]+\.[a-z]+/[A-Za-z0-9._/-]+"
# Every `module@version` a Dockerfile instruction names, however it is quoted or flagged.
MODULE_VERSION = re.compile(r"(?P<path>" + GO_PATH + r")@(?P<version>[^\s\"';&|)=]+)")
# The only version spelling this check can follow: a build ARG, optionally behind a literal `v`.
ARG_USE = re.compile(r"(?P<prefix>v?)\$(?:\{(?P<braced>\w+)\}|(?P<plain>\w+))")
# An xk6 extension named without a version, which builds whatever is newest.
UNVERSIONED_EXTENSION = re.compile(r"--with[\s=]+[\"']?" + GO_PATH + r"(?![A-Za-z0-9._/@-])")
ARG_ASSIGNMENT = re.compile(r"(?<![\w-])(?P<key>\w+)=(?P<raw>\"[^\"]*\"|'[^']*'|[^\s\\]*)")
# The image the native executable is compiled in; a property line, never a comment.
BUILDER_IMAGE_PROPERTY = re.compile(r"^quarkus\.native\.builder-image\s*[=:]\s*(?P<ref>\S+)\s*$")
JAVA_LITERAL = re.compile(r"\"(?P<ref>[a-z0-9][a-z0-9._/-]*:[A-Za-z0-9._-]+@sha256:[0-9a-f]{64})\"")


class Undetermined(Exception):
    """A reference could not be read or resolved."""


def tracked_files(repo):
    result = subprocess.run(["git", "-C", str(repo), "ls-files"], capture_output=True, text=True)
    if result.returncode != 0:
        raise Undetermined("git ls-files failed: " + result.stderr.strip())
    return result.stdout.splitlines()


def kind_of(path):
    name = path.rsplit("/", 1)[-1]
    if "Dockerfile" in name:
        return "dockerfile"
    if name.startswith("docker-compose") and name.endswith((".yml", ".yaml")):
        return "compose"
    if name.endswith(".java"):
        return "java"
    if name == "application.properties" and "/src/main/" in path:
        return "properties"
    return None


def parse_reference(ref, where):
    match = re.fullmatch(REFERENCE, ref)
    if not match:
        raise Undetermined(f"{where}: cannot read image reference '{ref}'")
    return match["name"], match["tag"], match["digest"]


def instructions(text):
    """Yields (keyword, [(line number, line)]) per Dockerfile instruction, comment lines dropped."""
    parts = []
    for number, line in enumerate(text.splitlines(), 1):
        stripped = line.strip()
        if not stripped or stripped.startswith("#"):
            continue
        parts.append((number, line))
        if not stripped.endswith("\\"):
            yield parts[0][1].split()[0].upper(), parts
            parts = []
    if parts:
        yield parts[0][1].split()[0].upper(), parts


def joined(parts):
    return " ".join(line.strip().removesuffix("\\").strip() for _, line in parts)


def dockerfile_references(path, text):
    """Yields (line number, reference) for every image a Dockerfile pulls."""
    stages = set()
    for keyword, parts in instructions(text):
        found = []
        if keyword == "FROM":
            match = FROM_ARGUMENTS.match(joined(parts))
            if not match:
                raise Undetermined(f"{path}:{parts[0][0]}: cannot read this FROM instruction")
            found.append(match["ref"])
        elif keyword in ("COPY", "ADD", "RUN"):
            found += [match["ref"] for match in SOURCE_REFERENCE.finditer(joined(parts))]
        for ref in found:
            if ref != "scratch" and ref.lower() not in stages and not ref.isdigit():
                yield next((number for number, line in parts if ref in line), parts[0][0]), ref
        if keyword == "FROM" and match["stage"]:
            stages.add(match["stage"].lower())


def line_references(path, kind, text):
    """Yields (line number, reference) for the image references of a Compose file, a properties
    file or a Java source."""
    for number, line in enumerate(text.splitlines(), 1):
        if kind == "compose":
            match = IMAGE_LINE.match(line)
            if match and match["ref"] not in LOCAL_IMAGE_VARIABLES:
                yield number, match["ref"]
        elif kind == "properties":
            match = BUILDER_IMAGE_PROPERTY.match(line)
            if match:
                yield number, match["ref"]
        else:
            for match in JAVA_LITERAL.finditer(line):
                yield number, match["ref"]


def references(repo, files):
    """Yields (path, line number, name, tag, digest) for every third-party image reference."""
    for path in files:
        kind = kind_of(path)
        if not kind:
            continue
        text = (repo / path).read_text(encoding="utf-8")
        found = dockerfile_references(path, text) if kind == "dockerfile" else line_references(path, kind, text)
        for number, ref in found:
            name, tag, digest = parse_reference(ref, f"{path}:{number}")
            if name not in LOCAL_IMAGES:
                yield path, number, name, tag, digest


def split_registry(name):
    first, _, rest = name.partition("/")
    if rest and "." in first:
        return first, rest
    return DOCKER_HUB, name if rest else "library/" + name


def fetch(url, headers=None, method="GET"):
    request = urllib.request.Request(url, headers=headers or {}, method=method)
    for attempt in range(1, ATTEMPTS + 1):
        try:
            return urllib.request.urlopen(request, timeout=30)
        except urllib.error.HTTPError:
            raise  # the registry answered; asking again changes nothing
        except OSError:
            if attempt == ATTEMPTS:
                raise
            time.sleep(2 * attempt)


def version_key(tag):
    return [int(part) for part in re.findall(r"\d+", tag)]


def tag_shape(tag):
    """A pattern matching tags that differ from `tag` in their version numbers only."""
    version = re.match(r"(v?)(\d+(?:\.\d+)*)(.*)", tag)
    if not version:
        raise Undetermined(f"tag '{tag}' carries no version number")
    prefix, numbers, suffix = version.groups()
    digits = r"\.".join([r"\d+"] * len(numbers.split(".")))
    return re.escape(prefix) + digits + re.escape(suffix)


def latest(name, tag):
    """Returns (newest tag, digest it serves) for the image."""
    host, repository = split_registry(name)
    if host not in TOKEN_URLS:
        raise Undetermined(f"{name}: no registry support for {host}")
    token = json.load(fetch(TOKEN_URLS[host].format(repository)))["token"]
    auth = {"Authorization": "Bearer " + token}
    if name in HELD_TAGS:
        newest = HELD_TAGS[name][0]
    else:
        shape = tag_shape(tag)
        found = []
        path = f"/v2/{repository}/tags/list?n=1000"
        while path:
            response = fetch(f"https://{host}{path}", auth)
            found += json.load(response).get("tags") or []
            following = re.search(r"<([^>]+)>;\s*rel=\"next\"", response.headers.get("Link") or "")
            path = following[1].replace(f"https://{host}", "") if following else None
        candidates = [t for t in found if re.fullmatch(shape, t)]
        if tag not in candidates:
            raise Undetermined(f"{name}: the tag listing does not contain the pinned tag {tag}")
        newest = max(candidates, key=version_key)
    head = fetch(f"https://{host}/v2/{repository}/manifests/{newest}", dict(auth, Accept=ACCEPT), "HEAD")
    digest = head.headers.get("docker-content-digest", "")
    if not re.fullmatch(r"sha256:[0-9a-f]{64}", digest):
        raise Undetermined(f"{name}:{newest}: the registry returned no digest")
    return newest, digest[len("sha256:"):]


def latest_go_module(path):
    """Returns the latest version of the module that provides `path`, a module or a package in it."""
    module = path
    while "/" in module:
        try:
            return json.load(fetch(f"https://proxy.golang.org/{module}/@latest"))["Version"]
        except urllib.error.HTTPError as error:
            if error.code not in (404, 410):
                raise
        module = module.rsplit("/", 1)[0]
    raise Undetermined(f"{path}: the Go module proxy knows no module for it")


def module_bindings(path, text):
    """Returns {ARG name: {(module path, literal `v` prefix)}} for the Go installs of a Dockerfile."""
    bindings = {}
    for keyword, parts in instructions(text):
        if keyword == "LABEL":
            continue
        command = joined(parts)
        where = f"{path}:{parts[0][0]}"
        if unversioned := UNVERSIONED_EXTENSION.search(command):
            raise Undetermined(f"{where}: '{unversioned[0]}' names a Go module without a version")
        for module in MODULE_VERSION.finditer(command):
            use = ARG_USE.fullmatch(module["version"])
            if not use:
                raise Undetermined(f"{where}: '{module[0]}' does not take its version from a build ARG")
            bindings.setdefault(use["braced"] or use["plain"], set()).add((module["path"], use["prefix"]))
    return bindings


def wanted_version(path, key, bound, targets):
    """The version `key` has to hold, or None when it follows nothing."""
    if key in VERSION_PARITY_ARGS:
        image = VERSION_PARITY_ARGS[key]
        if image not in targets:
            raise Undetermined(f"{path}: {key} has no {image} pin to follow")
        return "v" + targets[image][0]
    if key not in bound:
        return None
    versions = set()
    for module, prefix in bound[key]:
        newest = latest_go_module(module)
        versions.add(newest.removeprefix("v") if prefix else newest)
    if len(versions) != 1:
        raise Undetermined(f"{path}: {key} installs modules with different latest versions: {sorted(versions)}")
    return versions.pop()


def build_arguments(repo, files, targets):
    """Yields (path, line number, old text, new text) for every version ARG of a Dockerfile."""
    for path in files:
        if kind_of(path) != "dockerfile":
            continue
        text = (repo / path).read_text(encoding="utf-8")
        bound = module_bindings(path, text)
        unread = set(bound) | {key for key in VERSION_PARITY_ARGS if re.search(r"\$\{?" + key + r"\b", text)}
        for keyword, parts in instructions(text):
            if keyword != "ARG":
                continue
            for number, line in parts:
                for match in ARG_ASSIGNMENT.finditer(line):
                    key, value = match["key"], match["raw"].strip("\"'")
                    if not value and (key in bound or key in VERSION_PARITY_ARGS):
                        raise Undetermined(f"{path}:{number}: {key} has an empty default")
                    wanted = wanted_version(path, key, bound, targets)
                    if wanted is None:
                        if re.match(r"v?\d+\.\d", value) or (key.endswith("_VERSION") and re.match(r"v?\d", value)):
                            raise Undetermined(
                                f"{path}:{number}: nothing says what {key}={value} is the version of")
                        continue
                    unread.discard(key)
                    yield path, number, match[0], match[0].replace(value, wanted)
        if unread:
            raise Undetermined(f"{path}: no ARG default to check for {', '.join(sorted(unread))}")


def check(repo):
    """Returns (stale findings, replacements per file)."""
    files = tracked_files(repo)
    found = list(references(repo, files))
    if not any(kind_of(item[0]) == "dockerfile" for item in found):
        raise Undetermined("no Dockerfile reference found - wrong --repo?")

    tags = {}
    for _, _, name, tag, _ in found:
        tags[name] = max(tags.get(name, tag), tag, key=version_key)
    targets = {name: latest(name, tag) for name, tag in sorted(tags.items())}

    stale, edits = [], {}
    for path, number, name, tag, digest in found:
        new_tag, new_digest = targets[name]
        if (tag, digest) == (new_tag, new_digest):
            continue
        old = f"{name}:{tag}" + (f"@sha256:{digest}" if digest else "")
        new = f"{name}:{new_tag}@sha256:{new_digest}"
        reason = "unpinned" if not digest else ("older version" if tag != new_tag else "older digest")
        stale.append(f"{path}:{number}: {reason}: {old} -> {new}")
        edits.setdefault(path, []).append(("line", number, old, new))
        if digest:
            # The same full pin quoted in documentation moves with it. ADRs record history.
            for doc in files:
                if doc.endswith((".adoc", ".md")) and not doc.startswith("doc/adr/") \
                        and old in (repo / doc).read_text(encoding="utf-8"):
                    edits.setdefault(doc, []).append(("all", None, old, new))
        if tag != new_tag and kind_of(path) in ("dockerfile", "compose"):
            # Tag-only restatements beside the pin (base.name label, cache_from).
            bare = re.escape(f"{name}:{tag}") + r"(?![A-Za-z0-9._@-])"
            edits.setdefault(path, []).append(("bare", None, bare, f"{name}:{new_tag}"))

    for path, number, old, new in build_arguments(repo, files, targets):
        if old != new:
            stale.append(f"{path}:{number}: older version: {old} -> {new}")
            edits.setdefault(path, []).append(("line", number, old, new))

    for name, (tag, reason) in HELD_TAGS.items():
        if name in targets:
            print(f"HELD: {name}:{tag} - {reason}")
    print(f"checked {len(found)} references to {len(targets)} images")
    return stale, edits


def apply(repo, edits):
    for path, changes in edits.items():
        text = (repo / path).read_text(encoding="utf-8")
        lines = text.split("\n")
        for mode, number, old, new in changes:
            if mode == "line":
                lines[number - 1] = lines[number - 1].replace(old, new, 1)
        text = "\n".join(lines)
        for mode, _, old, new in changes:
            if mode == "all":
                text = text.replace(old, new)
            elif mode == "bare":
                text = re.sub(old, new, text)
        (repo / path).write_text(text, encoding="utf-8")


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--repo", default=".", type=pathlib.Path, help="repository root")
    parser.add_argument("--write", action="store_true", help="rewrite stale pins in place")
    args = parser.parse_args()
    try:
        stale, edits = check(args.repo)
    except (Undetermined, OSError, ValueError, KeyError) as error:
        print(f"CANNOT DETERMINE: {error}", file=sys.stderr)
        return 2
    if not stale:
        print("CURRENT: every image pin is the latest")
        return 0
    print("\n".join(stale))
    if args.write:
        apply(args.repo, edits)
        print(f"REWROTE {len(edits)} files - review the diff, update prose, and verify")
    else:
        print(f"STALE: {len(stale)} pins")
    return 1


if __name__ == "__main__":
    sys.exit(main())
