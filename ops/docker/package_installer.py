"""Assemble the install package an operator actually receives.

The package is a directory, not an archive of the source tree: compose, the generic
configuration template, the gateway, the host and maintenance tools, the licence material and
the user documentation — everything needed to run the image, and nothing that would let a
reader mistake it for a source checkout.

Two rules it enforces:

* the entry list is explicit. A new file does not become part of the package because it exists
  in the repository; someone adds it here after reviewing it.
* every packaged file is hashed into `SHA256SUMS` and `verify` recomputes them, so a package
  that was edited in transit is refused rather than installed.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import shutil
import subprocess
import sys
from pathlib import Path

FORMAT = 1

# (source relative to the repository, destination relative to the package). Directories are
# expanded recursively, minus the exclude list below.
ENTRIES = (
    ("ops/docker/compose.yaml", "compose.yaml"),
    ("ops/docker/compose.format.yaml", "compose.format.yaml"),
    ("ops/docker/compose.role-installer.yaml", "compose.role-installer.yaml"),
    ("ops/docker/pg-runtime.sh", "pg-runtime.sh"),
    ("ops/docker/.env.example", ".env.example"),
    ("ops/docker/gateway", "gateway"),
    ("ops/docker/Dockerfile", "docker/Dockerfile"),
    ("ops/docker/images.lock.json", "docker/images.lock.json"),
    (".dockerignore", "docker/.dockerignore"),
    ("ops/docker/opsutil.py", "tools/opsutil.py"),
    ("ops/docker/backup.py", "tools/backup.py"),
    ("ops/docker/backup_db_guard.py", "tools/backup_db_guard.py"),
    ("ops/docker/backup_host_guard.py", "tools/backup_host_guard.py"),
    ("ops/docker/restore_db_guard.py", "tools/restore_db_guard.py"),
    ("ops/docker/format_compose.py", "tools/format_compose.py"),
    ("ops/docker/offline_roles.py", "tools/offline_roles.py"),
    ("ops/docker/role_policy.py", "tools/role_policy.py"),
    ("ops/docker/upgrade.py", "tools/upgrade.py"),
    ("ops/docker/restore.py", "tools/restore.py"),
    ("ops/docker/host", "tools/host"),
    ("ops/docker/install", "tools/install"),
    ("contracts/release-contract.json", "tools/install/release-contract.json"),
    # The four user documents only. `docs/docker/` also holds internal research notes that must
    # never ship: an explicit list is the only way to keep them out of a public package.
    ("docs/docker/install.md", "docs/install.md"),
    ("docs/docker/operations.md", "docs/operations.md"),
    ("docs/docker/backup-restore.md", "docs/backup-restore.md"),
    ("docs/docker/troubleshooting.md", "docs/troubleshooting.md"),
    ("THIRD_PARTY_NOTICES.md", "licenses/THIRD_PARTY_NOTICES.md"),
    ("LICENSE", "licenses/LICENSE"),
    ("NOTICE", "licenses/NOTICE"),
)

# Never packaged, even inside an allowed directory: tests, caches and the private schema copy is
# allowed only where the tools need it at runtime.
EXCLUDED_NAMES = ("__pycache__", ".pytest_cache")
EXCLUDED_SUFFIXES = (".pyc", ".pyo", ".tmp")
# Operator tools ship without their own tests and without the developer-only fixture generator:
# a package is a product, not a checkout.
EXCLUDED_PREFIXES = ("test_",)
EXCLUDED_FILES = ("generate_fixture.py",)


class Rejected(Exception):
    pass


def require(condition, reason):
    if not condition:
        raise Rejected(reason)


def _git(repo, *arguments):
    """A Git answer, or None when this tree is not a repository (an export, a tarball)."""
    try:
        completed = subprocess.run(("git", "-C", str(repo), *arguments), capture_output=True, text=True,
                                   timeout=30, check=False)
    except (OSError, subprocess.SubprocessError):
        return None
    if completed.returncode != 0:
        return None
    return completed.stdout.strip()


def _source_state(repo):
    """What this package was built from, recorded rather than asserted.

    The package cannot prove its own freshness: `verify` only shows internal consistency, because
    both `SHA256SUMS` and this file are produced from the same bytes. A stale tree therefore builds a
    package that verifies perfectly — which is exactly how an operator once received documents that
    the source had already corrected. Recording the commit, whether tracked files were modified, and
    a digest over the packaged entries gives the release gate an independent value to compare against
    an immutable tag; it is deliberately not an assertion this tool could pass by construction.
    """
    inside = _git(repo, "rev-parse", "--is-inside-work-tree")
    if inside != "true":
        return {"git": False, "commit": None, "dirty": None}
    commit = _git(repo, "rev-parse", "HEAD")
    status = _git(repo, "status", "--porcelain", "--untracked-files=no")
    return {"git": True, "commit": commit, "dirty": bool(status) if status is not None else None}


def _entries_digest(target, copied):
    """One digest over every packaged entry, so any single stale file changes it."""
    lines = []
    for path in sorted(copied, key=lambda item: item.relative_to(target).as_posix()):
        lines.append(hashlib.sha256(path.read_bytes()).hexdigest() + "  " + path.relative_to(target).as_posix())
    return hashlib.sha256("".join(line + "\n" for line in lines).encode("ascii")).hexdigest()


def build(repo, output, version, image_reference, notes=None):
    repo, output = Path(repo), Path(output)
    require(repo.is_dir(), "repository directory missing")
    require(output.is_dir(), "output directory missing")
    require(all(character.isalnum() or character in "-._" for character in version) and version,
            "version must be a simple tag-like string")
    try:
        schema = json.loads((repo / "contracts/release-contract.json").read_bytes())["expectedSchemaVersion"]
        example = (repo / "ops/docker/.env.example").read_text(encoding="utf-8").splitlines()
    except (OSError, KeyError, TypeError, ValueError) as failure:
        raise Rejected("invalid installer release schema inputs") from failure
    require(type(schema) is int and 1 <= schema <= 9999 and
            [line for line in example if line.startswith("AGENTSMASTER_SCHEMA_VERSION=")] ==
            ["AGENTSMASTER_SCHEMA_VERSION=" + str(schema)],
            "installer schema example does not match the release contract")
    target = output / ("agentscommander-" + version + "-install")
    require(not target.exists(), "package directory already exists; a build never appends to one")
    target.mkdir(parents=True)

    copied = []
    for source_name, destination_name in ENTRIES:
        source = repo / source_name
        require(source.exists(), "package entry missing from the repository: " + source_name)
        destination = target / destination_name
        if source.is_dir():
            _copy_directory(source, destination, copied, target)
        else:
            destination.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(source, destination)
            copied.append(destination)
    require(copied, "package would be empty")

    manifest = {
        "format": FORMAT,
        "version": version,
        "image": image_reference,
        "entrypoint": "README-INSTALL.md",
        "notes": notes or "See docs/install.md; the compose file and .env.example are the whole configuration surface.",
        "source": _source_state(repo),
        "entries": {"count": len(copied), "sha256": _entries_digest(target, copied)},
    }
    (target / "release.json").write_text(json.dumps(manifest, indent=2, sort_keys=True) + "\n",
                                         encoding="ascii")
    install_note = (
        "# agentsCommander " + version + " install package\n\n"
        "1. Read `docs/install.md`.\n"
        "2. Copy `.env.example` to `.env` and fill in the image references. This package was built\n"
        "   for `" + image_reference + "`; if the tag you loaded on this host differs, the loaded\n"
        "   tag is the one to use (`docker images | grep agentscommander`).\n"
        "   Keep the release schema V" + str(schema) + " for both app and migrate.\n"
        "3. Pre-create `config/` and `data/` owned by uid/gid 10001 (mode 0700): the install stage\n"
        "   runs as that user and cannot repair a directory it does not own.\n"
        "4. Mint the installation: `docker compose --profile init run --rm init`\n"
        "5. Migrate: `docker compose --profile migrate run --rm migrate`\n"
        "6. Create the deployment record: `docker compose --profile install-record run --rm install-record`\n"
        "7. Start `docker compose up -d`, then complete setup and the host registration.\n\n"
        "The tools under `tools/` are the only supported way to register, back up, upgrade or\n"
        "restore this deployment. `tools/host/host_maintenance.py` holds the signing key: run it\n"
        "on the host, never inside a container.\n"
    )
    (target / "README-INSTALL.md").write_text(install_note, encoding="ascii")

    sums = []
    for path in sorted(target.rglob("*")):
        if path.is_file() and path.name != "SHA256SUMS":
            sums.append((hashlib.sha256(path.read_bytes()).hexdigest(), path.relative_to(target).as_posix()))
    (target / "SHA256SUMS").write_text("".join(f"{digest}  {name}\n" for digest, name in sums), encoding="ascii")
    return target, len(sums) + 1


def verify(package):
    package = Path(package)
    require(package.is_dir(), "package directory missing")
    listing = package / "SHA256SUMS"
    require(listing.is_file(), "package has no SHA256SUMS")
    manifest = package / "release.json"
    require(manifest.is_file(), "package has no release.json")
    body = json.loads(manifest.read_text(encoding="ascii"))
    require(body.get("format") == FORMAT, "unsupported package format")
    require(body.get("version") and body.get("image"), "package manifest is incomplete")

    recorded = {}
    for line in listing.read_text(encoding="ascii").splitlines():
        require(len(line) > 66 and line[64:66] == "  ", "malformed checksum line")
        recorded[line[66:]] = line[:64]
    require(recorded, "package has no checksums")

    actual = {path.relative_to(package).as_posix(): path for path in package.rglob("*")
              if path.is_file() and path.name != "SHA256SUMS"}
    require(set(actual) == set(recorded),
            "packaged file set changed: "
            + ",".join(sorted(set(actual).symmetric_difference(recorded))[:5]))
    for name, path in actual.items():
        require(hashlib.sha256(path.read_bytes()).hexdigest() == recorded[name],
                "packaged file changed: " + name)
    return body, len(actual)


def _copy_directory(source, destination, copied, package_root):
    for path in sorted(source.rglob("*")):
        relative = path.relative_to(source)
        if any(part in EXCLUDED_NAMES for part in relative.parts):
            continue
        if path.suffix in EXCLUDED_SUFFIXES:
            continue
        if path.name.startswith(EXCLUDED_PREFIXES) or path.name in EXCLUDED_FILES:
            continue
        if not path.is_file():
            continue
        out = destination / relative
        out.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(path, out)
        require(package_root in out.parents, "package entry escaped the package")
        copied.append(out)


def emit(body):
    sys.stdout.write(json.dumps(body, sort_keys=True, separators=(",", ":"), ensure_ascii=True) + "\n")


def build_parser():
    parser = argparse.ArgumentParser(prog="package_installer.py", description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)
    make = sub.add_parser("build")
    make.add_argument("--repo", required=True)
    make.add_argument("--out", required=True)
    make.add_argument("--version", required=True)
    make.add_argument("--image", required=True)
    check = sub.add_parser("verify")
    check.add_argument("--package", required=True)
    return parser


def main(argv):
    arguments = build_parser().parse_args(argv)
    try:
        if arguments.command == "build":
            target, count = build(arguments.repo, arguments.out, arguments.version, arguments.image)
            emit({"result": "OK", "command": "build", "package": str(target), "files": count})
        else:
            body, count = verify(arguments.package)
            emit({"result": "OK", "command": "verify", "version": body["version"], "files": count})
    except (Rejected, OSError, json.JSONDecodeError) as failure:
        emit({"result": "REFUSED", "reason": str(failure) or "REFUSED"})
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
