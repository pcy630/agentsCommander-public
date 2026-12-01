#!/usr/bin/env python3
"""Install the pinned agent CLIs into the image (build time only; never runs in the container).

`pins.json` (ops/docker/probe/cli_compat/pins.json) is the verified npm-tarball list: for every entry
this script downloads the exact tarball URL, checks both the recorded sha256 and the npm `integrity`
sha512, and only then installs the tarball files into one prefix with `npm install --ignore-scripts`.
Nothing is fetched by package name, so a registry tag change cannot alter the image, and no install
script runs during the build.

A verified tarball is not a verified tree: npm resolves the rest of the closure itself. After the
install every pin is compared with the `package-lock.json` npm wrote (version and integrity), every
launcher the pins declare must exist, and each pin's declared dependency closure -- the scoped
provider packages, the ACP chain and the ranges the published manifest leaves open -- must match
the recorded resolution. A declared version probe then runs the installed launcher once.

Usage: install_cli.py --pins <pins.json> --prefix /opt/cli
"""
import argparse
import base64
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile


def fail(reason):
    print("install_cli refused: " + reason, file=sys.stderr)
    raise SystemExit(2)


def download(url, destination):
    result = subprocess.run(["curl", "--fail", "--silent", "--show-error", "--location",
                             "--retry", "3", "--retry-delay", "2",
                             "--output", str(destination), url])
    if result.returncode != 0:
        fail("download failed for " + url)


def verify(entry, payload):
    data = payload.read_bytes()
    sha256 = hashlib.sha256(data).hexdigest()
    if sha256 != entry.get("sha256"):
        fail("sha256 mismatch for %s: %s != %s" % (entry.get("url"), sha256, entry.get("sha256")))
    integrity = entry.get("integrity") or ""
    if not integrity.startswith("sha512-"):
        fail("pins entry lacks a sha512 integrity value: " + str(entry.get("url")))
    algorithm, _, encoded = integrity.partition("-")
    if algorithm != "sha512":
        fail("unsupported integrity algorithm: " + algorithm)
    expected = base64.b64encode(hashlib.sha512(data).digest()).decode("ascii")
    if expected != encoded:
        fail("integrity mismatch for " + str(entry.get("url")))


def install(prefix, tarballs, npm, binaries=(), runner=subprocess.run, pinned_dependencies=()):
    prefix.mkdir(parents=True, exist_ok=True)
    manifest = prefix / "package.json"
    if not manifest.exists():
        manifest.write_text(json.dumps({"name": "agentsmaster-cli", "private": True,
                                        "version": "0.0.0"}, indent=2) + "\n", encoding="utf-8")
    # No `--no-save`: the lock file is the only place the resolved optional platform package
    # (and its integrity) is recorded, and that record is what keeps the native binary pinned.
    command = [npm, "install", "--ignore-scripts", "--no-audit", "--no-fund",
               *[str(tarball) for tarball in tarballs], *pinned_dependencies]
    result = runner(command, cwd=str(prefix))
    if result.returncode != 0:
        fail("npm install failed")
    verify_binaries(prefix, binaries)


def expected_binaries(pins):
    """Every launcher the pins promise, in declaration order.

    The names are data, not a literal in this file: a provider added to `pins.json` without a
    `binaries` list would otherwise be installed and never checked, which is exactly how the image
    ended up without a launcher once already.
    """
    names = []
    for entry in pins:
        if is_platform_build(entry):
            continue
        declared = entry.get("binaries")
        if not isinstance(declared, list) or not declared or not all(
                isinstance(name, str) and name.strip() for name in declared):
            fail("pin declares no usable binaries: " + str(entry.get("package")))
        names.extend(declared)
    return tuple(names)


def verify_binaries(prefix, binaries):
    """The launchers the pins declared must exist in the installed tree."""
    installed = prefix / "node_modules" / ".bin"
    for expected in binaries:
        candidate = installed / expected
        if not candidate.exists():
            fail("expected CLI binary is missing: " + str(candidate))


def _lock(prefix):
    lock_path = prefix / "package-lock.json"
    if not lock_path.exists():
        fail("npm produced no package-lock.json; the installed tree cannot be pinned")
    return json.loads(lock_path.read_text(encoding="utf-8")).get("packages", {})


def verify_pinned_resolution(prefix, pins):
    """Every installable pin must be the exact package npm resolved, by version and integrity.

    Downloading and verifying a tarball proves the bytes this script handed to npm. It does not
    prove what ended up in the tree, because npm resolves the rest of the closure itself.
    """
    locked = _lock(prefix)
    for entry in pins:
        if is_platform_build(entry):
            continue
        location = "node_modules/" + str(entry["package"])
        resolved = locked.get(location)
        if resolved is None:
            fail("pinned package was not installed: " + location)
        if resolved.get("version") != entry["version"]:
            fail("pinned package version drifted: %s %s != %s"
                 % (location, resolved.get("version"), entry["version"]))
        if resolved.get("integrity") != entry["integrity"]:
            fail("pinned package integrity drifted: " + location)


def verify_closure(prefix, pins):
    """The declared part of the resolved tree -- not a byte lock over the whole npm closure.

    What this proves, all from the tree npm actually wrote to `package-lock.json`:

    * every installed `@deepseek-ai/dsh*` package is the release the top pin names. Only the harness
      family is exact-pinned by the published package; the `@deepseek-ai/cordis*`, `cosmokit` and
      `schemastery` framework packages ship on their own version lines and are checked by the
      `ranged` list below instead;
    * the packages the ACP profile is reached through (`required`) and the dependencies the
      published manifest leaves as open ranges (`ranged`) match the version and integrity recorded
      for this pin. Anything else in the tree is NOT pinned here: npm still resolves ~370 other
      packages (transitive ranges, platform optional packages), and this function makes no claim
      about them;
    * nothing was fetched from a source other than the public registry, except this installer's own
      verified local tarballs -- identified by the pinned package location, its pinned version and
      integrity, and the tarball file name. A transitive `file:` dependency is refused.
    """
    locked = _lock(prefix)
    local = _local_artifacts(pins)
    for location, resolved in locked.items():
        if not location:
            continue
        source = resolved.get("resolved")
        if not source or source.startswith("https://registry.npmjs.org/"):
            continue
        if not source.startswith("file:"):
            fail("package was not fetched from the pinned registry: %s %s" % (location, source))
        pinned = local.get(location)
        if pinned is None:
            fail("local artifact outside the pinned install set: %s %s" % (location, source))
        if os.path.basename(source[len("file:"):]) != pinned["file"]:
            fail("local artifact is not the pinned tarball: %s %s" % (location, source))
        if resolved.get("version") != pinned["version"]:
            fail("local artifact version drifted: %s %s != %s"
                 % (location, resolved.get("version"), pinned["version"]))
        if resolved.get("integrity") != pinned["integrity"]:
            fail("local artifact integrity drifted: " + location)
    for entry in pins:
        closure = entry.get("closure")
        if not closure:
            continue
        snapshot_prefix, version = closure["scopedPrefix"], closure["scopedVersion"]
        ranged = {item["name"] for item in closure.get("ranged", [])}
        for location, resolved in locked.items():
            name = location.rsplit("node_modules/", 1)[-1]
            if not location or not name.startswith(snapshot_prefix) or name in ranged:
                continue
            if resolved.get("version") != version:
                fail("scoped dependency drifted: %s %s != %s"
                     % (name, resolved.get("version"), version))
        for item in closure.get("required", []) + closure.get("ranged", []):
            location = "node_modules/" + item["name"]
            resolved = locked.get(location)
            if resolved is None:
                fail("declared dependency was not installed: " + item["name"])
            if resolved.get("version") != item["version"]:
                fail("declared dependency version drifted: %s %s != %s"
                     % (item["name"], resolved.get("version"), item["version"]))
            if resolved.get("integrity") != item["integrity"]:
                fail("declared dependency integrity drifted: " + item["name"])


def _local_artifacts(pins):
    """`node_modules/<package>` -> the pin this installer handed to npm as a local tarball."""
    artifacts = {}
    for entry in pins:
        if is_platform_build(entry):
            continue
        artifacts["node_modules/" + str(entry["package"])] = {
            "file": str(entry["file"]), "version": entry["version"], "integrity": entry["integrity"]}
    return artifacts


def check_version_output(probe, returncode, stdout, stderr):
    """The pinned version must be the whole answer, not a substring of it.

    `0.2.1-rc.50` and a two-line `0.2.1-rc.5`/`0.2.1-rc.4` both contain `0.2.1-rc.5`. A substring test
    therefore cannot tell this release from a later one, from mixed output, or from a banner printed
    before the version, so the probe declares the exact stdout of the pinned build instead. Noise on
    stderr and a non-zero exit are failures for the same reason: the pinned CLI prints its version and
    nothing else (evidence: the B1 `--version` probe in the protocol baseline record).
    """
    expected = probe.get("stdout")
    if not isinstance(expected, str) or not expected:
        fail("version probe declares no expected stdout")
    if returncode != 0:
        fail("version probe exited %s" % returncode)
    if (stderr or "").strip():
        fail("version probe wrote to stderr: " + stderr.strip()[:200])
    observed = (stdout or "").strip()
    if observed != expected:
        fail("version probe reported %r, not %r" % (observed[:200], expected))


def verify_version(prefix, pins):
    """The installed launcher must report the pinned version.

    Only declared probes are run, and only on POSIX: npm writes a shebang shim there, while a
    Windows checkout gets a `.cmd` wrapper this build never executes. The launcher's raw output is
    printed here and nowhere else: this is the one place where the shipped binary speaks for itself.
    """
    if os.name != "posix":
        return
    installed = prefix / "node_modules" / ".bin"
    for entry in pins:
        probe = entry.get("version_probe")
        if is_platform_build(entry) or not probe:
            continue
        for binary in entry.get("binaries") or ():
            completed = subprocess.run([str(installed / binary), *probe["args"]],
                                       capture_output=True, text=True, timeout=120)
            check_version_output(probe, completed.returncode, completed.stdout, completed.stderr)
            print("ran %s %s -> %r" % (binary, " ".join(probe["args"]),
                                        (completed.stdout or "").strip()[:80]))


def is_platform_build(entry):
    """`0.162.1-linux-x64` is the vendored binary, not a second CLI to install.

    Installing it alongside the meta package makes npm treat it as the same package
    (`@openai/codex`) at a different version, which overwrites the launcher and leaves no
    `.bin/codex`. The meta package already declares it as a platform optional dependency, so the
    verified way to pin it is to install the meta package and check the resolution afterwards.
    """
    return "-linux-" in str(entry.get("version", ""))


def platform_location(entry):
    """`@openai/codex` at `0.162.1-linux-x64` installs as `@openai/codex-linux-x64`.

    The pins file records the package as the meta name because the tarball really is
    published under it; only the version suffix distinguishes the platform build.
    """
    version = str(entry.get("version", ""))
    base, _, suffix = version.partition("-")
    if not suffix:
        fail("platform pin has no platform suffix: " + entry["package"])
    return "node_modules/" + str(entry["package"]) + "-" + suffix


def verify_platform_resolution(prefix, pins):
    """Every pin that was not installed must still be the exact package npm resolved."""
    locked = _lock(prefix)
    for entry in pins:
        if not is_platform_build(entry):
            continue
        location = platform_location(entry)
        resolved = locked.get(location)
        if resolved is None:
            fail("platform package was not installed: " + location)
        if resolved.get("version") != entry["version"]:
            fail("platform package version drifted: %s != %s" % (resolved.get("version"), entry["version"]))
        if resolved.get("integrity") != entry["integrity"]:
            fail("platform package integrity drifted: " + location)


def main(argv=None):
    parser = argparse.ArgumentParser(add_help=True)
    parser.add_argument("--pins", required=True)
    parser.add_argument("--prefix", required=True)
    arguments = parser.parse_args(argv)
    pins = json.loads(Path(arguments.pins).read_text(encoding="utf-8"))
    if not isinstance(pins, list) or not pins:
        fail("pins.json must be a non-empty array")
    binaries = expected_binaries(pins)
    npm = shutil.which("npm")
    if npm is None:
        fail("npm is required in the build stage")
    prefix = Path(arguments.prefix)
    with tempfile.TemporaryDirectory() as workspace:
        tarballs = []
        for entry in pins:
            destination = Path(workspace) / entry["file"]
            download(entry["url"], destination)
            verify(entry, destination)
            if is_platform_build(entry):
                print("verified platform build %s@%s sha256=%s"
                      % (entry["package"], entry["version"], entry["sha256"]))
                continue
            tarballs.append(destination)
            print("pinned %s@%s sha256=%s" % (entry["package"], entry["version"], entry["sha256"]))
        if not tarballs:
            fail("no installable CLI package in pins.json")
        # Request the already-declared top-level versions explicitly. npm may use separate nested
        # versions where other tools require them. The original integrity verifier still decides.
        dependencies = sorted({
            f"{item['name']}@{item['version']}"
            for entry in pins for group in ("required", "ranged")
            for item in entry.get("closure", {}).get(group, ())
        })
        install(prefix, tarballs, npm, binaries=binaries, pinned_dependencies=dependencies)
        verify_pinned_resolution(prefix, pins)
        verify_platform_resolution(prefix, pins)
        verify_closure(prefix, pins)
        verify_version(prefix, pins)
    print("installed %d pinned CLI packages into %s" % (len(tarballs), prefix))
    return 0


if __name__ == "__main__":
    sys.exit(main())
