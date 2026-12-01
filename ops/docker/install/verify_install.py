#!/usr/bin/env python3
"""Read-only verification of one host installation directory.

`docker compose up -d` is not the proof that an installation is usable: a hand-edited
`install.properties`, a `config/` that the app cannot read as uid 10001, a truncated `auth.key` or a
`compose.yaml` with `privileged: true` all produce a stack that either refuses to start much later or
starts with a wider privilege than the release claims. This tool answers the question before the
stack is started, and it is the same answer for an operator, for the installation smoke test and for
CI.

What it asserts, and nothing beyond it:

* the host layout below is present, and (on POSIX) `config/`, `data/` and every persistent data
  directory are 0700 and -- when this runs as root, the only identity that can fix it -- owned by
  10001; the private files are 0600;
* `install.properties` carries exactly the 13 keys `ContainerInstallation.load` requires, its
  identities have the shapes the Java side enforces, and its eight path values are the fixed
  container layout (a hand-edited path would point the app at another deployment's data);
* `install.marker` is the independently provisioned copy: same five identity values;
* `db.properties` carries exactly `url/username/password/schema` and a legal schema name;
* `trust-public.pem` is an SPKI PEM (`-----BEGIN PUBLIC KEY-----`, base64 body, DER SEQUENCE) and is
  not a private key. The signature is *not* verified here: the host ledger is the only thing that can
  and it is deliberately not part of this directory;
* `config/evidence` exists (the host writes signed envelopes into it; the app only reads);
* `compose.yaml` names the three services and contains no `privileged`, no `docker.sock` and no
  `network_mode: host`.

Layout verified here is the *host* layout, which mirrors the container layout but is not derived
from it: `<install-dir>/config` is bind-mounted to `/etc/agentsmaster` and `<install-dir>/data` to
`/var/lib/agentsmaster`, so the recorded container paths are compared against `layout`'s constants
while the files themselves are read from the host directories.

One line of JSON on stdout, exit 0 when every check passed and 2 otherwise. Nothing is written,
created or repaired: a verifier that repaired would hide the drift it exists to find.
"""
import base64
import binascii
import json
import os
import re
import stat
import sys
from pathlib import Path

import layout

IDENTITY_KEYS = ("installation.id", "deployment.id", "storage.id", "restore.epoch", "install.operation")
PATH_KEYS = ("install.marker", "trust.public-key", "evidence.root", "live.identity",
             "helper.executable", "helper.script", "helper.state-root", "helper.socket-root")
INSTALL_KEYS = IDENTITY_KEYS + PATH_KEYS
DB_KEYS = ("url", "username", "password", "schema")

# The host directories that the compose file mounts and the installer owns.
CONFIG_DIR = "config"
DATA_DIR = "data"
EVIDENCE_DIR = "evidence"
COMPOSE_FILE = "compose.yaml"
PRIVATE_FILES = ("install.properties", "install.marker", "db.properties", "auth.key")
DATA_DIRECTORIES = ("projects", "attachments", "logs", "cli-home", "helper-state",
                    "helper-sockets", "live")
SERVICES = ("gateway", "app", "db")

IDENTIFIER = re.compile(r"[A-Za-z0-9][A-Za-z0-9_.:-]{0,511}")
DIGEST = re.compile(r"[0-9a-f]{64}")
SCHEMA = re.compile(r"[a-z][a-z0-9_]{0,62}")

FIXED_PATHS = {
    "install.marker": layout.INSTALL_MARKER,
    "trust.public-key": layout.TRUST_PUBLIC_KEY,
    "evidence.root": layout.EVIDENCE_ROOT,
    "live.identity": layout.LIVE_IDENTITY,
    "helper.executable": layout.HELPER_EXECUTABLE,
    "helper.script": layout.HELPER_SCRIPT,
    "helper.state-root": layout.HELPER_STATE_ROOT,
    "helper.socket-root": layout.HELPER_SOCKET_ROOT,
}

PEM_HEADER = "-----BEGIN PUBLIC KEY-----"
PEM_FOOTER = "-----END PUBLIC KEY-----"
MAX_PEM = 8192
MAX_PROPERTIES = 65536
AUTH_KEY_BYTES = 32

PRIVILEGED = re.compile(r"^\s*privileged\s*:", re.MULTILINE)
HOST_NETWORK = re.compile(r"^\s*network_mode\s*:\s*[\"']?host\b", re.MULTILINE)
SERVICE_KEY = {name: re.compile(r"^\s{2}" + name + r"\s*:", re.MULTILINE) for name in SERVICES}

POSIX = os.name == "posix"
ROOT = os.geteuid() == 0 if POSIX else False

USAGE = "usage: verify_install.py --root DIR\n"


class Result:
    """The ordered check log: one entry per assertion, the first failure names the refusal."""

    def __init__(self):
        self.entries = []

    def record(self, name, reason):
        entry = {"name": name, "ok": reason is None}
        if reason is not None:
            entry["reason"] = reason
        self.entries.append(entry)
        return reason

    @property
    def failure(self):
        return next((entry["reason"] for entry in self.entries if not entry["ok"]), None)


def properties(path, keys):
    """`(values, None)` for exactly `keys`, or `(None, reason)` for anything else.

    Same strictness as `install_init.parse_properties`: no duplicates, no continuation lines, no
    leading whitespace, UTF-8 only. A commented line is allowed because a restored file may carry one.
    """
    if path.is_symlink() or not path.is_file():
        return None, "MISSING"
    try:
        data = path.read_bytes()
    except OSError:
        return None, "UNREADABLE"
    if len(data) > MAX_PROPERTIES:
        return None, "TOO_LARGE"
    try:
        text = data.decode("utf-8")
    except UnicodeDecodeError:
        return None, "NOT_UTF8"
    values = {}
    for line in text.splitlines():
        if not line.strip() or line.lstrip().startswith(("#", "!")):
            continue
        if line[0].isspace() or "=" not in line:
            return None, "MALFORMED"
        key, _, value = line.partition("=")
        key = key.strip()
        value = value.lstrip()
        if not key or key in values:
            return None, "MALFORMED"
        values[key] = value
    if set(values) != set(keys):
        return None, "KEYS"
    return {key: values[key] for key in keys}, None


def private_directory(path):
    """A directory that only the runtime identity can read, list or enter."""
    if path.is_symlink() or not path.is_dir():
        return "NOT_A_DIRECTORY"
    if not POSIX:
        return None
    info = path.stat()
    if stat.S_IMODE(info.st_mode) != 0o700:
        return "PERMISSIONS"
    # Ownership can only be repaired by root, and a non-root run cannot even assert it meaningfully.
    if ROOT and (info.st_uid, info.st_gid) != (layout.APP_UID, layout.APP_GID):
        return "OWNER"
    return None


def private_file(path):
    """A regular file that only the runtime identity can read."""
    if path.is_symlink() or not path.is_file():
        return "NOT_A_FILE"
    if not POSIX:
        return None
    info = path.stat()
    if stat.S_IMODE(info.st_mode) != 0o600:
        return "PERMISSIONS"
    if ROOT and (info.st_uid, info.st_gid) != (layout.APP_UID, layout.APP_GID):
        return "OWNER"
    return None


def install_record(config):
    """The 13-key install configuration, or the reason it is not the one this release writes."""
    values, reason = properties(config / "install.properties", INSTALL_KEYS)
    if reason is not None:
        return None, reason
    for key in ("installation.id", "deployment.id", "storage.id"):
        if not IDENTIFIER.fullmatch(values[key]):
            return None, "IDENTIFIER"
    for key in ("restore.epoch", "install.operation"):
        if not DIGEST.fullmatch(values[key]):
            return None, "DIGEST"
    for key in PATH_KEYS:
        if values[key] != FIXED_PATHS[key]:
            return None, "PATH"
    return values, None


def marker(record, config):
    """The marker is the independent copy of the identity: it must agree exactly."""
    values, reason = properties(config / "install.marker", IDENTITY_KEYS)
    if reason is not None:
        return reason
    for key in IDENTITY_KEYS:
        if values[key] != record[key]:
            return "MISMATCH"
    return None


def database(config):
    values, reason = properties(config / "db.properties", DB_KEYS)
    if reason is not None:
        return reason
    if any(not values[key].strip() for key in DB_KEYS):
        return "EMPTY_VALUE"
    if not SCHEMA.fullmatch(values["schema"]):
        return "SCHEMA"
    return None


def auth_key(config):
    path = config / "auth.key"
    if path.is_symlink() or not path.is_file():
        return "MISSING"
    try:
        if len(path.read_bytes()) != AUTH_KEY_BYTES:
            return "LENGTH"
    except OSError:
        return "UNREADABLE"
    return None


def trust_public_key(config):
    """Shape only: an SPKI PEM, not a private key, with a DER SEQUENCE body."""
    path = config / "trust-public.pem"
    if path.is_symlink() or not path.is_file():
        return "MISSING"
    try:
        data = path.read_bytes()
    except OSError:
        return "UNREADABLE"
    if len(data) > MAX_PEM:
        return "TOO_LARGE"
    try:
        text = data.decode("ascii")
    except UnicodeDecodeError:
        return "NOT_PEM"
    if "PRIVATE KEY" in text:
        return "PRIVATE_KEY"
    lines = [line.strip() for line in text.splitlines() if line.strip()]
    if len(lines) < 3 or lines[0] != PEM_HEADER or lines[-1] != PEM_FOOTER:
        return "NOT_SPKI"
    try:
        der = base64.b64decode("".join(lines[1:-1]), validate=True)
    except (binascii.Error, ValueError):
        return "NOT_BASE64"
    if len(der) < 32 or der[0] != 0x30:
        return "NOT_DER"
    return None


def compose(root):
    """The shipped compose file: three services, no host escape hatch."""
    path = root / COMPOSE_FILE
    if path.is_symlink() or not path.is_file():
        return "MISSING"
    try:
        text = path.read_text(encoding="utf-8")
    except (OSError, UnicodeDecodeError):
        return "UNREADABLE"
    if PRIVILEGED.search(text):
        return "PRIVILEGED"
    if "docker.sock" in text:
        return "DOCKER_SOCKET"
    if HOST_NETWORK.search(text):
        return "HOST_NETWORK"
    missing = [name for name, pattern in SERVICE_KEY.items() if not pattern.search(text)]
    if missing:
        return "SERVICES_MISSING"
    return None


def verify(root):
    """Every check in a fixed order; the first failure is the refusal reason."""
    root = Path(root)
    config = root / CONFIG_DIR
    data = root / DATA_DIR
    result = Result()
    result.record("install.directory", None if root.is_dir() and not root.is_symlink()
                  else "NOT_A_DIRECTORY")
    result.record("config.directory", private_directory(config))
    result.record("data.directory", private_directory(data))

    record, reason = install_record(config)
    result.record("install.properties", reason)
    result.record("install.marker",
                  "DEPENDS_ON_INSTALL_PROPERTIES" if record is None else marker(record, config))
    result.record("db.properties", database(config))
    result.record("auth.key", auth_key(config))
    result.record("trust-public.pem", trust_public_key(config))
    result.record("evidence.directory", private_directory(config / EVIDENCE_DIR))
    for name in DATA_DIRECTORIES:
        result.record("data." + name, private_directory(data / name))
    for name in PRIVATE_FILES:
        result.record("file." + name, private_file(config / name))
    result.record("compose.yaml", compose(root))
    return result


def emit(stream, result, reason=None):
    """One JSON line; the exit code is the result, not a separate channel."""
    refused = reason is not None or result.failure is not None
    body = {"result": "REFUSED" if refused else "OK", "checks": result.entries}
    if refused:
        body["reason"] = reason or result.failure
    stream.write(json.dumps(body, separators=(",", ":")) + "\n")
    return 2 if refused else 0


def root_argument(argv):
    """`--root <dir>` exactly once; the install directory is the only input."""
    root = None
    index = 0
    while index < len(argv):
        if argv[index] != "--root" or index + 1 >= len(argv) or root is not None:
            return None
        root = argv[index + 1]
        index += 2
    return Path(root) if root else None


def main(argv=None, out=None, err=None):
    args = list(sys.argv[1:] if argv is None else argv)
    output = sys.stdout if out is None else out
    failure_stream = sys.stderr if err is None else err
    if args in (["--help"], ["-h"]):
        print(USAGE, end="", file=failure_stream)
        return 0
    root = root_argument(args)
    if root is None or not root.is_absolute():
        print("verify_install refused: INSTALL_ROOT_REQUIRED", file=failure_stream)
        return emit(output, Result(), "USAGE")
    return emit(output, verify(root))


if __name__ == "__main__":
    sys.exit(main())
