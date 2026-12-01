"""Shared helpers for the container operator tools (backup, upgrade, restore).

These tools run on the host, next to the install directory, and never inside a container.
They only need three things from the outside world: a JSON document, a content digest and a
subprocess. Everything here is stdlib so a fresh host needs nothing but python3.
"""

from __future__ import annotations

import datetime as _datetime
import hashlib
import json
import os
import secrets
import subprocess
import tarfile
from pathlib import Path, PurePosixPath

HEX64 = __import__("re").compile(r"^[0-9a-f]{64}$")
MANIFEST_FORMAT = 1


class Rejected(Exception):
    """A precise, operator-readable refusal that never contains a secret."""


def require(condition, reason):
    if not condition:
        raise Rejected(reason)


def is_hex64(value):
    return isinstance(value, str) and HEX64.fullmatch(value) is not None


def utc_stamp():
    return _datetime.datetime.now(_datetime.timezone.utc).strftime("%Y%m%dT%H%M%SZ")


def utc_now():
    return _datetime.datetime.now(_datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def new_digest():
    return secrets.token_hex(32)


def sha256_file(path, chunk=1048576):
    digest = hashlib.sha256()
    with Path(path).open("rb") as handle:
        while True:
            block = handle.read(chunk)
            if not block:
                break
            digest.update(block)
    return digest.hexdigest()


def sha256_bytes(raw):
    return hashlib.sha256(raw).hexdigest()


def fsync_directory(path):
    """Persist directory entries on POSIX; Windows does not expose directory fsync here."""
    if os.name != "posix":
        return
    descriptor = os.open(path, os.O_RDONLY | getattr(os, "O_DIRECTORY", 0))
    try:
        os.fsync(descriptor)
    finally:
        os.close(descriptor)


def canonical(value):
    return json.dumps(value, sort_keys=True, separators=(",", ":"), ensure_ascii=True).encode("ascii")


def write_json(path, value, mode=0o600):
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    temporary = path.with_name(path.name + "." + secrets.token_hex(6) + ".tmp")
    with temporary.open("xb") as handle:
        handle.write(json.dumps(value, indent=2, sort_keys=True).encode("ascii") + b"\n")
        handle.flush()
        os.fsync(handle.fileno())
    os.replace(temporary, path)
    if os.name == "posix":
        os.chmod(path, mode)
    return path


def read_json(path, limit=4 * 1024 * 1024):
    path = Path(path)
    require(path.is_file(), "file missing: " + path.name)
    require(not path.is_symlink(), "symlink refused: " + path.name)
    raw = path.read_bytes()
    require(len(raw) <= limit, "document too large: " + path.name)
    try:
        return json.loads(raw)
    except ValueError as failure:
        raise Rejected("invalid JSON: " + path.name) from failure


def read_properties(path, limit=65536):
    """Strict `key=value` reader: duplicates are a refusal, not last-one-wins."""
    path = Path(path)
    require(path.is_file(), "configuration file missing: " + path.name)
    raw = path.read_bytes()
    require(len(raw) <= limit, "configuration file too large: " + path.name)
    values = {}
    for line in raw.decode("utf-8").splitlines():
        stripped = line.strip()
        if not stripped or stripped.startswith("#"):
            continue
        require("=" in stripped, "configuration line without '=' in " + path.name)
        name, value = stripped.split("=", 1)
        name = name.strip()
        require(name not in values, "duplicate configuration key in " + path.name + ": " + name)
        values[name] = value.strip()
    return values


def write_properties(path, values, order, mode=0o600):
    require(set(values) == set(order), "configuration key set changed")
    body = "".join(f"{name}={values[name]}\n" for name in order)
    path = Path(path)
    temporary = path.with_name(path.name + "." + secrets.token_hex(6) + ".tmp")
    with temporary.open("x", encoding="utf-8") as handle:
        handle.write(body)
        handle.flush()
        os.fsync(handle.fileno())
    os.replace(temporary, path)
    if os.name == "posix":
        os.chmod(path, mode)
    return path


def run(argv, timeout=1800, input_bytes=None):
    """Run one host command, capturing output. Never echoes a secret because it never echoes input."""
    try:
        completed = subprocess.run(argv, capture_output=True, timeout=timeout, check=False, input=input_bytes)
    except (OSError, subprocess.TimeoutExpired) as failure:
        raise Rejected("command unavailable: " + str(argv[0])) from failure
    return completed.returncode, completed.stdout, completed.stderr


def require_private(path, kind="directory"):
    """Owner-only permissions on a directory or file; a POSIX-only check by construction."""
    if os.name != "posix":
        return
    path = Path(path)
    mode = path.stat().st_mode & 0o777
    require(mode & 0o077 == 0, "permissions too open on " + kind + ": " + path.name)


def under_prefix(parts, prefixes):
    """True when `parts` lies at or below one of the given relative prefixes.

    A prefix is a tuple of path parts, so `("cli-home", ".codex", "tmp", "arg0")` matches that
    directory and everything inside it, and never `.../arg00` or `.../arg0-backup`.
    """
    return any(tuple(parts[:len(prefix)]) == tuple(prefix) for prefix in prefixes)


def archive(source, target, exclude=(), *, exclude_root_only=False, exclude_prefixes=()):
    """Write a deterministic tar.gz of one directory tree, skipping the excluded names.

    `exclude` skips by name (a whole top-level entry with `exclude_root_only`, otherwise any path
    component); `exclude_prefixes` skips one exact relative subtree, for a runtime directory that
    is nested below a directory the bundle must otherwise keep.
    """
    source, target = Path(source), Path(target)
    require(source.is_dir(), "archive source missing: " + source.name)
    with tarfile.open(target, "w:gz") as bundle:
        for path in sorted(source.rglob("*")):
            relative = path.relative_to(source)
            if ((relative.parts and relative.parts[0] in exclude) if exclude_root_only
                    else any(part in exclude for part in relative.parts)):
                continue
            if under_prefix(relative.parts, exclude_prefixes):
                continue
            info = bundle.gettarinfo(str(path), arcname=str(relative))
            info.uid = info.gid = 0
            info.uname = info.gname = ""
            info.mtime = 0
            if path.is_file():
                with path.open("rb") as handle:
                    bundle.addfile(info, handle)
            else:
                bundle.addfile(info)
    if os.name == "posix":
        os.chmod(target, 0o600)
    return target


def validated_archive_members(bundle):
    """Reject ambiguous paths, links and special members before inspecting or extracting a tar."""
    members = bundle.getmembers()
    seen = set()
    for member in members:
        name = PurePosixPath(member.name)
        require(bool(member.name) and "\\" not in member.name and not name.is_absolute() and
                bool(name.parts) and ".." not in name.parts and (member.isdir() or member.isfile()),
                "unsafe archive member")
        canonical = name.as_posix()
        require(canonical not in seen, "duplicate archive member")
        seen.add(canonical)
    return members


def extract(archive_path, target, allowed_prefixes=None):
    """Extract with a hard containment check; a member escaping the target aborts the restore."""
    archive_path, target = Path(archive_path), Path(target)
    require(archive_path.is_file(), "archive missing: " + archive_path.name)
    target.mkdir(parents=True, exist_ok=True)
    resolved = target.resolve()
    with tarfile.open(archive_path, "r:gz") as bundle:
        for member in validated_archive_members(bundle):
            name = Path(member.name)
            require(not name.is_absolute() and ".." not in name.parts, "unsafe archive member")
            if allowed_prefixes is not None:
                require(name.parts and name.parts[0] in allowed_prefixes, "unexpected archive member")
            require(not member.issym() and not member.islnk(), "archive links are refused")
            destination = (resolved / name).resolve()
            require(destination == resolved or resolved in destination.parents, "archive escapes the target")
            bundle.extract(member, resolved, filter="data")
    return target


def emit(body):
    import sys

    sys.stdout.write(json.dumps(body, sort_keys=True, separators=(",", ":"), ensure_ascii=True) + "\n")
    sys.stdout.flush()


def refuse(failure):
    emit({"result": "REFUSED", "reason": str(failure) or "REFUSED"})
    return 2
