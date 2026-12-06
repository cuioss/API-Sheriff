#!/usr/bin/env python3
"""Report what a platform image's native executable links, as evidence for a `.trivyignore` entry.

A scanner reports every package in the image, including libraries the gateway executable never loads.
Before a finding in such a library is accepted for a release, the claim "the executable does not use it"
has to be measured, once per platform, because the two executables are built separately. This reads
the executable with `readelf` and reports:

  * the shared libraries it needs (`DT_NEEDED`),
  * how many of its dynamic symbols are undefined OpenSSL symbols (`SSL_`, `OSSL_`, `EVP_`),
  * which OpenSSL-related library names appear as text in the file (informational only: a class or
    resource name that mentions `libssl` proves nothing about linkage).

Exit codes: 0 no OpenSSL linkage found, 1 the executable needs a `libssl`/`libcrypto` library or imports
OpenSSL symbols, 2 could not determine. An unreadable executable is never a pass.

Usage:
  inspect-image-binary.py --image ghcr.io/cuioss/api-sheriff@sha256:<digest> --platform linux/arm64
  inspect-image-binary.py --binary path/to/application

`--image` pulls the image for `--platform`, copies `--path` (default `/app/application`) out of a
stopped container and removes the container. Pulling an arm64 image on an amd64 host is fine: it is
inspected, not run. Requires `readelf`, and `docker` for `--image`.
"""
import argparse
import pathlib
import re
import shutil
import subprocess
import sys
import tempfile

OPENSSL_NEEDED = re.compile(r"\blib(ssl|crypto)\b")
OPENSSL_SYMBOL = re.compile(r"\bUND\b.*\b(?:SSL_|OSSL_|EVP_)")
LIBRARY_NAME = re.compile(rb"(libssl|libcrypto|netty[_-]tcnative)")


def run(*args):
    return subprocess.run(args, capture_output=True, text=True, check=False)


def cannot_determine(reason):
    """Exit 2: an undeterminable measurement is never a pass."""
    print(f"CANNOT DETERMINE: {reason}", file=sys.stderr)
    raise SystemExit(2)


def extract(image, platform, path, target):
    """Copy `path` out of `image` (pulled for `platform`) into `target`; raise SystemExit(2) on failure."""
    pulled = run("docker", "pull", "--platform", platform, image)
    if pulled.returncode:
        cannot_determine(f"docker pull {platform} {image} failed: {pulled.stderr.strip()[-300:]}")
    created = run("docker", "create", "--platform", platform, image)
    if created.returncode or not created.stdout.strip():
        cannot_determine(f"docker create failed: {created.stderr.strip()[-300:]}")
    container = created.stdout.strip()
    try:
        copied = run("docker", "cp", f"{container}:{path}", str(target))
    finally:
        run("docker", "rm", container)
    if copied.returncode:
        cannot_determine(f"docker cp {path} failed: {copied.stderr.strip()[-300:]}")


def inspect(binary):
    """Return (machine, needed, undefined_openssl_symbols, library_names) for an ELF file."""
    if shutil.which("readelf") is None:
        cannot_determine("readelf is not installed")
    header = run("readelf", "-h", str(binary))
    dynamic = run("readelf", "-d", str(binary))
    symbols = run("readelf", "--dyn-syms", "-W", str(binary))
    if header.returncode or dynamic.returncode or symbols.returncode:
        cannot_determine(f"readelf could not read {binary} as an ELF file")
    machine = next((line.split(":", 1)[1].strip() for line in header.stdout.splitlines() if "Machine" in line), "unknown")
    needed = re.findall(r"\(NEEDED\).*\[(.*)\]", dynamic.stdout)
    undefined = [line.strip() for line in symbols.stdout.splitlines() if OPENSSL_SYMBOL.search(line)]
    names = sorted({m.decode() for m in LIBRARY_NAME.findall(pathlib.Path(binary).read_bytes())})
    return machine, needed, undefined, names


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("--image", help="image reference, preferably @sha256:<digest>")
    source.add_argument("--binary", help="an executable already on disk")
    parser.add_argument("--platform", help="linux/amd64 or linux/arm64 (required with --image)")
    parser.add_argument("--path", default="/app/application", help="executable path inside the image")
    args = parser.parse_args()
    if args.image and not args.platform:
        parser.error("--platform is required with --image")

    with tempfile.TemporaryDirectory() as scratch:
        if args.image:
            target = pathlib.Path(scratch) / "application"
            extract(args.image, args.platform, args.path, target)
            label = f"{args.image} ({args.platform})"
        else:
            target = pathlib.Path(args.binary)
            label = str(target)
        machine, needed, undefined, names = inspect(target)

    print(f"=== {label}")
    print(f"machine:                      {machine}")
    print(f"needed libraries:             {', '.join(needed) or '(none)'}")
    print(f"undefined OpenSSL symbols:    {len(undefined)}")
    print(f"library names in the file:    {', '.join(names) or '(none)'}  [informational]")
    linked = [lib for lib in needed if OPENSSL_NEEDED.search(lib)]
    if linked or undefined:
        print(f"RESULT: the executable links OpenSSL ({', '.join(linked) or 'by symbol'})")
        return 1
    print("RESULT: no OpenSSL library is needed and no OpenSSL symbol is imported")
    return 0


if __name__ == "__main__":
    sys.exit(main())
