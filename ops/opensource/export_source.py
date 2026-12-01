#!/usr/bin/env python3
"""Export an explicitly reviewed set of blobs from one immutable Git commit."""
import argparse
import ctypes
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import stat
import subprocess
import sys
import tempfile
import unicodedata


VERSION = "1.0"
METADATA = ".opensource-export.json"
PRIVATE_COMPONENTS = {".git", ".svn", ".hg", ".superpowers", ".codex", ".local",
                      ".workbuddy", ".idea", "envinfo", "private", "secrets",
                      "runbooks", "node_modules", "target"}
PRIVATE_PREFIXES = ("docs/superpowers/", "docs/plans/", "ops/inventory/")
RESERVED = {"con", "prn", "aux", "nul", "conin$", "conout$"} | {
    prefix + str(number) for prefix in ("com", "lpt") for number in range(1, 10)}


class ExportError(Exception):
    pass


def digest(data):
    return hashlib.sha256(data).hexdigest()


def encoded(value):
    return (json.dumps(value, ensure_ascii=False, sort_keys=True, indent=2) + "\n").encode("utf-8")


def no_duplicate_keys(pairs):
    value = {}
    for key, item in pairs:
        if key in value:
            raise ExportError("duplicate JSON key: " + key)
        value[key] = item
    return value


def read_json(data):
    try:
        return json.loads(data.decode("utf-8"), object_pairs_hook=no_duplicate_keys)
    except (ValueError, UnicodeError) as exc:
        raise ExportError("invalid UTF-8 JSON") from exc


def safe_path(value, allow_metadata=False):
    if not isinstance(value, str) or not value or unicodedata.normalize("NFC", value) != value:
        raise ExportError("path must be a nonempty NFC POSIX relative path")
    parts = value.split("/")
    for part in parts:
        if (not part or part in (".", "..") or part.endswith((".", " "))
                or any(ord(c) < 32 or ord(c) == 127 or c in '<>:"\\|?*' for c in part)
                or part.split(".", 1)[0].casefold() in RESERVED
                or part.casefold() in PRIVATE_COMPONENTS
                or (part.casefold().startswith(".env") and part.casefold() != ".env.example")):
            raise ExportError("unsafe or private path: " + value)
    lowered = value.casefold()
    if lowered.startswith(PRIVATE_PREFIXES) or (lowered == METADATA and not allow_metadata):
        raise ExportError("reserved or private path: " + value)
    return value


def checked_paths(paths):
    seen = set()
    spellings = {}
    for path in paths:
        safe_path(path)
        parts = path.split("/")
        for i in range(1, len(parts) + 1):
            prefix = "/".join(parts[:i])
            old = spellings.setdefault(prefix.casefold(), prefix)
            if old != prefix:
                raise ExportError("case-colliding directory/file path: " + path)
        folded = path.casefold()
        if folded in seen:
            raise ExportError("duplicate or case-colliding path: " + path)
        seen.add(folded)
    # A file cannot also be another approved file's parent, including case aliases.
    for path in seen:
        parts = path.split("/")
        if any("/".join(parts[:i]) in seen for i in range(1, len(parts))):
            raise ExportError("file/directory path collision")


def git(repo, *args):
    env = {key: value for key, value in os.environ.items() if not key.startswith("GIT_")}
    env.update(GIT_NO_REPLACE_OBJECTS="1", GIT_NO_LAZY_FETCH="1", GIT_CONFIG_NOSYSTEM="1",
               GIT_CONFIG_GLOBAL=os.devnull, GIT_OPTIONAL_LOCKS="0")
    result = subprocess.run(["git", "--no-replace-objects", "--no-lazy-fetch", "-C", str(repo), *args],
                            stdout=subprocess.PIPE, stderr=subprocess.PIPE, env=env)
    if result.returncode:
        raise ExportError("Git object lookup failed: " + result.stderr.decode("utf-8", "replace").strip())
    return result.stdout


def read_tree(repo, commit):
    object_format = git(repo, "rev-parse", "--show-object-format").decode().strip()
    length = {"sha1": 40, "sha256": 64}.get(object_format)
    if length is None or not re.fullmatch("[0-9a-f]{" + str(length) + "}", commit):
        raise ExportError("--commit must be a complete lowercase commit object ID")
    if git(repo, "cat-file", "-t", commit).strip() != b"commit":
        raise ExportError("--commit must name a commit object")
    result = {}
    for record in git(repo, "ls-tree", "-rz", "--full-tree", commit).split(b"\0"):
        if not record:
            continue
        header, raw_path = record.split(b"\t", 1)
        mode, kind, oid = header.decode("ascii").split()
        # Undecodable unapproved paths have no bearing on the explicit allowlist.
        try:
            path = raw_path.decode("utf-8")
        except UnicodeError:
            continue
        result[path] = (mode, kind, oid)
    return result


def read_blob(repo, tree, path):
    if path not in tree:
        raise ExportError("approved file missing from commit: " + path)
    mode, kind, oid = tree[path]
    if kind != "blob" or mode not in ("100644", "100755"):
        raise ExportError("only regular Git blobs are allowed (no symlink/submodule): " + path)
    data = git(repo, "cat-file", "blob", oid)
    if data.startswith(b"version https://git-lfs.github.com/spec/v1"):
        raise ExportError("LFS pointers require separately reviewed object handling: " + path)
    return data, mode


def parse_rules(data):
    rules = read_json(data)
    if (not isinstance(rules, dict) or set(rules) != {"schemaVersion", "policyVersion", "files"}
            or type(rules["schemaVersion"]) is not int or rules["schemaVersion"] != 1
            or not isinstance(rules["policyVersion"], str) or not rules["policyVersion"].strip()
            or not isinstance(rules["files"], list) or not rules["files"]):
        raise ExportError("manifest requires schemaVersion=1, policyVersion, and nonempty files")
    paths = []
    for entry in rules["files"]:
        if (not isinstance(entry, dict) or set(entry) != {"path", "purpose", "review"}
                or any(not isinstance(entry[key], str) or not entry[key].strip()
                       for key in ("purpose", "review"))):
            raise ExportError("each rule requires exact path, purpose, and review")
        paths.append(entry["path"])
    checked_paths(paths)
    return rules, paths


def inside(path, parent):
    return path == parent or parent in path.parents


def destination(path, repo):
    requested = Path(path).absolute()
    if requested.is_symlink() or requested.exists():
        raise ExportError("output must be a new, nonexistent directory")
    resolved = requested.resolve()
    if inside(resolved, repo) or any(p.casefold() == ".git" for p in resolved.parts):
        raise ExportError("output must be outside the source repository and all .git directories")
    if not resolved.parent.is_dir():
        raise ExportError("output parent must already exist")
    return resolved


def publish(stage, out):
    """Rename atomically without replacing a directory created by another writer."""
    if os.name == "nt":
        os.rename(stage, out)  # Windows refuses any existing destination.
    elif sys.platform.startswith("linux"):
        libc = ctypes.CDLL(None, use_errno=True)
        rename = getattr(libc, "renameat2", None)
        if rename is None:
            raise ExportError("atomic no-replace rename unavailable on this platform")
        rename.argtypes = [ctypes.c_int, ctypes.c_char_p, ctypes.c_int, ctypes.c_char_p, ctypes.c_uint]
        rename.restype = ctypes.c_int
        if rename(-100, os.fsencode(stage), -100, os.fsencode(out), 1):
            code = ctypes.get_errno()
            raise OSError(code, os.strerror(code))
    else:
        raise ExportError("atomic no-replace publish currently supports Windows and Linux only")


def export_source(repo, commit, manifest, out, receipt=None):
    repo = Path(repo).resolve(strict=True)
    if git(repo, "rev-parse", "--is-bare-repository").strip() != b"true":
        repo = Path(os.fsdecode(git(repo, "rev-parse", "--show-toplevel").rstrip(b"\r\n"))).resolve()
    safe_path(manifest)
    out = destination(out, repo)
    receipt_path = None
    if receipt is not None:
        receipt_path = Path(receipt).absolute()
        if (receipt_path.exists() or receipt_path.is_symlink()
                or inside(receipt_path.resolve(), out)
                or not receipt_path.parent.is_dir()):
            raise ExportError("private receipt must be a new file outside the public output")
        receipt_path = receipt_path.resolve()
    tree = read_tree(repo, commit)
    rules_bytes, _ = read_blob(repo, tree, manifest)
    rules, paths = parse_rules(rules_bytes)
    blobs = []
    entries = []
    for path in sorted(paths):
        data, mode = read_blob(repo, tree, path)
        blobs.append((path, data, mode))
        entries.append({"path": path, "mode": mode, "size": len(data), "sha256": digest(data)})
    metadata = {"schemaVersion": 1, "exporterVersion": VERSION,
                "rules": {"path": manifest, "policyVersion": rules["policyVersion"],
                          "sha256": digest(rules_bytes)},
                "files": entries, "contentSha256": digest(encoded(entries))}
    stage = Path(tempfile.mkdtemp(prefix=".opensource-stage-", dir=out.parent))
    receipt_created = False
    try:
        for path, data, mode in blobs:
            target = stage / path
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(data)
            target.chmod(0o755 if mode == "100755" else 0o644)
        (stage / METADATA).write_bytes(encoded(metadata))
        (stage / METADATA).chmod(0o644)
        verify(stage)
        if receipt_path is not None:
            # Exclusive creation: a private receipt is never overwritten.
            descriptor = os.open(receipt_path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
            with os.fdopen(descriptor, "wb") as handle:
                receipt_created = True
                handle.write(encoded({"schemaVersion": 1, "sourceCommit": commit,
                                      "manifestPath": manifest, "rulesSha256": digest(rules_bytes),
                                      "publicMetadataSha256": digest(encoded(metadata)),
                                      "output": str(out), "unapprovedEntryCount": len(tree) - len(paths)}))
        publish(stage, out)
    except BaseException:
        if receipt_created:
            receipt_path.unlink()
        raise
    finally:
        if stage.exists():
            shutil.rmtree(stage)
    return metadata


def verify_mode(path, expected):
    mode = path.lstat().st_mode
    if not stat.S_ISREG(mode):
        raise ExportError("not a regular file: " + str(path))
    if os.name == "nt":
        # NTFS does not encode POSIX executable bits; Git mode remains in metadata.
        if not mode & stat.S_IWRITE:
            raise ExportError("Windows writable-mode drift: " + str(path))
    elif stat.S_IMODE(mode) != (0o755 if expected == "100755" else 0o644):
        raise ExportError("POSIX mode drift: " + str(path))


def verify(root):
    root = Path(root).absolute()
    if (root.is_symlink() or not root.is_dir()
            or (os.name == "nt" and root.lstat().st_file_attributes & stat.FILE_ATTRIBUTE_REPARSE_POINT)):
        raise ExportError("verify requires a real exported directory")
    metadata_path = root / METADATA
    verify_mode(metadata_path, "100644")
    metadata = read_json(metadata_path.read_bytes())
    if (not isinstance(metadata, dict) or set(metadata) != {
            "schemaVersion", "exporterVersion", "rules", "files", "contentSha256"}
            or metadata["schemaVersion"] != 1 or metadata["exporterVersion"] != VERSION
            or not isinstance(metadata["files"], list) or not metadata["files"]):
        raise ExportError("invalid export metadata")
    rules = metadata["rules"]
    if (not isinstance(rules, dict) or set(rules) != {"path", "policyVersion", "sha256"}
            or not isinstance(rules["policyVersion"], str) or not rules["policyVersion"].strip()
            or not isinstance(rules["sha256"], str) or not re.fullmatch("[0-9a-f]{64}", rules["sha256"])):
        raise ExportError("invalid rule provenance")
    safe_path(rules["path"])
    paths = []
    for entry in metadata["files"]:
        if (not isinstance(entry, dict) or set(entry) != {"path", "mode", "size", "sha256"}
                or entry["mode"] not in ("100644", "100755")
                or type(entry["size"]) is not int or entry["size"] < 0
                or not isinstance(entry["sha256"], str)
                or not re.fullmatch("[0-9a-f]{64}", entry["sha256"])):
            raise ExportError("invalid file entry in export metadata")
        paths.append(entry["path"])
    checked_paths(paths)
    if metadata["contentSha256"] != digest(encoded(metadata["files"])):
        raise ExportError("content inventory hash drift")
    expected_files = set(paths) | {METADATA}
    expected_dirs = set()
    for path in paths:
        parts = path.split("/")
        expected_dirs.update("/".join(parts[:i]) for i in range(1, len(parts)))
    actual_files, actual_dirs = set(), set()
    for parent, dirs, files in os.walk(root, followlinks=False):
        for name in dirs + files:
            path = Path(parent) / name
            if (path.is_symlink() or (os.name == "nt"
                    and path.lstat().st_file_attributes & stat.FILE_ATTRIBUTE_REPARSE_POINT)):
                raise ExportError("symlink/junction in exported tree")
            relative = path.relative_to(root).as_posix()
            (actual_dirs if path.is_dir() else actual_files).add(relative)
    if actual_files != expected_files or actual_dirs != expected_dirs:
        raise ExportError("exported file/directory set drift (missing or added entries)")
    for entry in metadata["files"]:
        target = root / entry["path"]
        verify_mode(target, entry["mode"])
        data = target.read_bytes()
        if len(data) != entry["size"] or digest(data) != entry["sha256"]:
            raise ExportError("content drift: " + entry["path"])
    if rules["path"] in paths:
        rules_data = (root / rules["path"]).read_bytes()
        reviewed_rules, approved = parse_rules(rules_data)
        if (digest(rules_data) != rules["sha256"]
                or reviewed_rules["policyVersion"] != rules["policyVersion"]
                or set(approved) != set(paths)):
            raise ExportError("exported rule provenance drift")
    return metadata


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo")
    parser.add_argument("--commit")
    parser.add_argument("--manifest")
    parser.add_argument("--out")
    parser.add_argument("--receipt", help="optional new PRIVATE receipt file, outside --out")
    parser.add_argument("--verify", metavar="EXPORTED_DIR")
    args = parser.parse_args(argv)
    try:
        if args.verify:
            if any((args.repo, args.commit, args.manifest, args.out, args.receipt)):
                raise ExportError("--verify cannot be combined with export arguments")
            verify(args.verify)
            print("Verified bytes and inventory; " + (
                "Windows writable modes checked; POSIX execute bits require Linux verification."
                if os.name == "nt" else "POSIX modes checked."))
        else:
            if not all((args.repo, args.commit, args.manifest, args.out)):
                raise ExportError("export requires --repo, --commit, --manifest, and --out")
            export_source(args.repo, args.commit, args.manifest, args.out, args.receipt)
            print("Exported reviewed Git blobs to a new directory.")
        return 0
    except (ExportError, OSError, UnicodeError, ValueError) as exc:
        print("export-source: " + str(exc), file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
