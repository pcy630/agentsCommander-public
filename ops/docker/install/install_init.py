#!/usr/bin/env python3
"""One-shot private installation: generate the fixed identity, the secrets and the directory layout.

What this stage owns (and only this):

* `/etc/agentsmaster/install.properties` -- exactly the 13 keys
  `ContainerInstallation.load` requires, no more and no less;
* `/etc/agentsmaster/install.marker` -- exactly the 5 identity keys, with the same values
  (`ContainerInstallation.load` re-reads it and refuses a mismatch);
* `/etc/agentsmaster/db.properties` -- exactly `url/username/password/schema`
  (`DatabaseConfig.load`), with a password that is never printed: `AGENTSMASTER_DB_PASSWORD` when the
  operator supplied one (Compose creates the database with the same value), a generated one otherwise;
* `/etc/agentsmaster/auth.key` -- 32 raw random bytes, the console's AES key
  (`AuthenticationKeyFile.ensure` requires exactly 32 private bytes);
* `/etc/agentsmaster/evidence` (0700) and the eight persistent data directories (0700), all owned by
  uid/gid 10001 when this runs as root.

What it deliberately does not own: the Ed25519 host trust key (R4 keeps the private key on the host
and only mounts the public half), `web.properties` (the operator's origin/database configuration) and
the database itself (the `--container-install-init` control command initialises the gate rows).

Idempotency rules, because this stage runs on every container start:

* every artifact present and consistent -> `INSTALL_INIT_OK state=EXISTING`, nothing is written;
* nothing present -> `INSTALL_INIT_OK state=CREATED`;
* identity files present but a secret missing (an interrupted first run) -> the missing secret is
  created and nothing else changes: `INSTALL_INIT_OK state=REPAIRED`;
* identity files present but inconsistent (marker drift, unknown keys, bad shapes), only one half of
  the identity record present, or a missing record while deployment data already exists ->
  `INSTALL_INIT_REFUSED reason=<REASON>` on stdout and exit 3. Nothing is rewritten, no key is
  regenerated and no identity is reset: recovering from that state is an explicit operator action.

The only argument is `--root <dir>` (default `/`) so the same code can be exercised in a temporary
directory. The values recorded in the files are always the container-absolute paths from `layout`,
never the test root.
"""
import os
import re
import secrets
import stat
import sys
from pathlib import Path

import layout

IDENTITY_KEYS = ("installation.id", "deployment.id", "storage.id", "restore.epoch", "install.operation")
PATH_KEYS = ("install.marker", "trust.public-key", "evidence.root", "live.identity",
             "helper.executable", "helper.script", "helper.state-root", "helper.socket-root")
INSTALL_KEYS = IDENTITY_KEYS + PATH_KEYS
DB_KEYS = ("url", "username", "password", "schema")

IDENTIFIER = re.compile(r"[A-Za-z0-9][A-Za-z0-9_.:-]{0,511}")
DIGEST = re.compile(r"[0-9a-f]{64}")
SCHEMA = re.compile(r"[a-z][a-z0-9_]{0,62}")
# Characters a generated token_urlsafe password can contain, so an operator-supplied one has the shape
# the properties file and the JDBC driver both handle without escaping.
PASSWORD = re.compile(r"[A-Za-z0-9_-]{16,128}")

DEFAULT_ROOT = "/"
DEFAULT_DB_URL = "jdbc:postgresql://db:5432/agentsmaster"
DEFAULT_DB_USERNAME = "am_app"
DEFAULT_DB_SCHEMA = "am"
AUTH_KEY_BYTES = 32
READ_LIMIT = 32768

STATE_CREATED = "CREATED"
STATE_EXISTING = "EXISTING"
STATE_REPAIRED = "REPAIRED"

USAGE = ("usage: install-init.py [--root DIR]\n"
         "environment: AGENTSMASTER_DB_URL, AGENTSMASTER_DB_USERNAME, AGENTSMASTER_DB_SCHEMA, "
         "AGENTSMASTER_DB_PASSWORD\n")


class Refused(Exception):
    """A refused install state: the caller must not touch anything."""

    def __init__(self, reason):
        self.reason = reason
        super().__init__(reason)


class Usage(Exception):
    """A refusal caused by the invocation or the environment, before any state is examined."""

    def __init__(self, reason):
        self.reason = reason
        super().__init__(reason)


def render(pairs):
    """`key=value` lines in the given order, LF, UTF-8, no escaping needed for these value shapes."""
    return "".join("%s=%s\n" % (key, pairs[key]) for key in pairs)


def private_directory(path):
    """Create `path` if needed and keep it 0700 and owned by the runtime uid."""
    if os.path.lexists(path):
        if os.path.islink(path) or not os.path.isdir(path):
            raise Refused("INSTALL_DIRECTORY_UNSAFE")
    else:
        path.mkdir(parents=True)
    harden(path, directory=True)


def harden(path, directory=False):
    """Repair ownership/permissions of an artifact without touching its bytes."""
    if os.name != "posix":
        return
    os.chmod(path, 0o700 if directory else 0o600)
    if os.geteuid() == 0:
        os.chown(path, layout.APP_UID, layout.APP_GID)


def write_private(path, data):
    """Publish `data` at `path` atomically, private from the first byte."""
    temporary = path.parent / (".%s-%s.tmp" % (path.name, secrets.token_hex(6)))
    descriptor = os.open(temporary, os.O_WRONLY | os.O_CREAT | os.O_EXCL
                         | getattr(os, "O_NOFOLLOW", 0), 0o600)
    try:
        with os.fdopen(descriptor, "wb") as stream:
            stream.write(data)
            stream.flush()
            os.fsync(stream.fileno())
        harden(temporary)
        os.replace(temporary, path)
    finally:
        if os.path.lexists(temporary):
            temporary.unlink()


def read_artifact(path, reason):
    """The bytes of an existing regular file, or None when it does not exist at all."""
    if not os.path.lexists(path):
        return None
    info = os.lstat(path)
    if stat.S_ISLNK(info.st_mode) or not stat.S_ISREG(info.st_mode) or info.st_size > READ_LIMIT:
        raise Refused(reason)
    try:
        with open(path, "rb") as stream:
            return stream.read(READ_LIMIT + 1)
    except OSError:
        raise Refused(reason)


def parse_properties(data, keys, reason):
    """Strict `key=value` parse: exactly `keys`, no duplicates, no continuation lines."""
    try:
        text = data.decode("utf-8")
    except UnicodeDecodeError:
        raise Refused(reason)
    values = {}
    for line in text.splitlines():
        if not line.strip() or line.lstrip().startswith(("#", "!")):
            continue
        if line[0].isspace() or "=" not in line:
            raise Refused(reason)
        key, _, value = line.partition("=")
        key = key.strip()
        value = value.lstrip()
        if not key or key in values:
            raise Refused(reason)
        values[key] = value
    if set(values) != set(keys):
        raise Refused(reason)
    return {key: values[key] for key in keys}


def new_identities():
    """The five identity values: stable once written, never derived from anything else."""
    return {
        "installation.id": "installation-" + secrets.token_hex(16),
        "deployment.id": "deployment-" + secrets.token_hex(16),
        "storage.id": "storage-" + secrets.token_hex(16),
        "restore.epoch": secrets.token_hex(32),
        "install.operation": secrets.token_hex(32),
    }


def install_properties(identities):
    """The 13-key install configuration for `identities`, with the fixed container paths."""
    properties = {key: identities[key] for key in IDENTITY_KEYS}
    properties.update({
        "install.marker": layout.INSTALL_MARKER,
        "trust.public-key": layout.TRUST_PUBLIC_KEY,
        "evidence.root": layout.EVIDENCE_ROOT,
        "live.identity": layout.LIVE_IDENTITY,
        "helper.executable": layout.HELPER_EXECUTABLE,
        "helper.script": layout.HELPER_SCRIPT,
        "helper.state-root": layout.HELPER_STATE_ROOT,
        "helper.socket-root": layout.HELPER_SOCKET_ROOT,
    })
    return properties


def validate_identities(values):
    """Shapes the Java side enforces, checked here so a bad record is refused before writing."""
    for key in ("installation.id", "deployment.id", "storage.id"):
        if not IDENTIFIER.fullmatch(values[key]):
            raise Refused("INSTALL_ID_INVALID")
    for key in ("restore.epoch", "install.operation"):
        if not DIGEST.fullmatch(values[key]):
            raise Refused("INSTALL_DIGEST_INVALID")
    return values


def load_record(install_path, marker_path):
    """The recorded identities, or None when this is a fresh install.

    A half-present record is not "mostly fine": the marker is the independently provisioned copy that
    proves the install properties were not edited, so one without the other is refused.
    """
    has_properties = os.path.lexists(install_path)
    has_marker = os.path.lexists(marker_path)
    if not has_properties and not has_marker:
        return None
    if has_properties != has_marker:
        raise Refused("INSTALL_IDENTITY_INCOMPLETE")
    recorded = parse_properties(read_artifact(install_path, "INSTALL_PROPERTIES_INVALID"),
                                INSTALL_KEYS, "INSTALL_PROPERTIES_INVALID")
    identities = validate_identities({key: recorded[key] for key in IDENTITY_KEYS})
    marker = parse_properties(read_artifact(marker_path, "INSTALL_MARKER_INVALID"),
                              IDENTITY_KEYS, "INSTALL_MARKER_INVALID")
    if any(marker[key] != identities[key] for key in IDENTITY_KEYS):
        raise Refused("INSTALL_MARKER_MISMATCH")
    if recorded != install_properties(identities):
        raise Refused("INSTALL_PROPERTIES_MISMATCH")
    return identities


def refuse_existing_state(root):
    """A missing identity record next to real state is not a fresh install.

    Covers both a deleted install record and a volume that already carries deployment data (a live
    identity, imported projects, attachments); recreating identities on top of that would silently
    fork the deployment, so the operator has to decide.
    """
    config_dir = layout.container_path(root, layout.CONFIG_DIR)
    for name in ("db.properties", "auth.key"):
        if os.path.lexists(config_dir / name):
            raise Refused("INSTALL_STATE_WITHOUT_RECORD")
    for directory in layout.DATA_DIRS:
        candidate = layout.container_path(root, directory)
        if not candidate.is_dir():
            continue
        try:
            if any(candidate.iterdir()):
                raise Refused("INSTALL_STATE_WITHOUT_RECORD")
        except OSError:
            raise Refused("INSTALL_STATE_WITHOUT_RECORD")


def database_password(env):
    """The password recorded in db.properties: the operator's when supplied, otherwise generated.

    Compose creates the database with the same value (`POSTGRES_PASSWORD`), so a password generated
    here could never match the server: an installation either owns its secret in the environment file
    or the two halves are unrelated. A supplied value is validated before anything is written and is
    never printed. An absent value keeps the generated default, which is what a manually prepared
    database (and every R5 test) expects.
    """
    raw = env.get("AGENTSMASTER_DB_PASSWORD")
    if raw is None or not raw.strip():
        return secrets.token_urlsafe(32)
    if not PASSWORD.fullmatch(raw):
        raise Usage("the database password must match [A-Za-z0-9_-]{16,128}: AGENTSMASTER_DB_PASSWORD "
                    "(in Compose, the operator's POSTGRES_PASSWORD)")
    return raw


def new_database(env, password):
    """The four-key database descriptor, with a password that never reaches stdout."""
    url = (env.get("AGENTSMASTER_DB_URL") or "").strip() or DEFAULT_DB_URL
    username = (env.get("AGENTSMASTER_DB_USERNAME") or "").strip() or DEFAULT_DB_USERNAME
    schema = (env.get("AGENTSMASTER_DB_SCHEMA") or "").strip() or DEFAULT_DB_SCHEMA
    if not SCHEMA.fullmatch(schema):
        raise Usage("AGENTSMASTER_DB_SCHEMA must match [a-z][a-z0-9_]{0,62}, not " + repr(schema))
    if any(character in url for character in "\r\n") or any(character in username
                                                            for character in "\r\n"):
        raise Usage("AGENTSMASTER_DB_URL/AGENTSMASTER_DB_USERNAME must be a single line")
    return {"url": url, "username": username, "password": password, "schema": schema}


def load_database(path):
    """The recorded descriptor, validated but never replaced (a restart reuses the same secret)."""
    data = read_artifact(path, "DB_CONFIG_INVALID")
    if data is None:
        return None
    values = parse_properties(data, DB_KEYS, "DB_CONFIG_INVALID")
    if any(not values[key].strip() for key in DB_KEYS) or not SCHEMA.fullmatch(values["schema"]):
        raise Refused("DB_CONFIG_INVALID")
    return values


def run(root, env):
    """Bring the install state to the fixed layout and return CREATED/EXISTING/REPAIRED."""
    root = Path(root)
    install_path = layout.container_path(root, layout.INSTALL_PROPERTIES)
    marker_path = layout.container_path(root, layout.INSTALL_MARKER)
    db_path = layout.container_path(root, layout.DB_PROPERTIES)
    auth_path = layout.container_path(root, layout.AUTH_KEY)
    config_dir = layout.container_path(root, layout.CONFIG_DIR)
    data_root = layout.container_path(root, layout.DATA_ROOT)
    evidence_root = layout.container_path(root, layout.EVIDENCE_ROOT)

    identities = load_record(install_path, marker_path)
    if identities is None:
        refuse_existing_state(root)

    # Every decision is made before the first write: a refusal must leave the volume untouched.
    database = load_database(db_path)
    password = database_password(env) if database is None else None
    auth_key = read_artifact(auth_path, "AUTH_KEY_INVALID")
    if auth_key is not None and len(auth_key) != AUTH_KEY_BYTES:
        raise Refused("AUTH_KEY_INVALID")

    state = STATE_CREATED if identities is None else STATE_EXISTING
    if identities is None:
        identities = validate_identities(new_identities())

    private_directory(config_dir)
    private_directory(data_root)
    for directory in layout.DATA_DIRS:
        private_directory(layout.container_path(root, directory))
    private_directory(evidence_root)

    if not os.path.lexists(install_path):
        write_private(install_path, render(install_properties(identities)).encode("utf-8"))
    if not os.path.lexists(marker_path):
        write_private(marker_path, render({key: identities[key] for key in IDENTITY_KEYS})
                      .encode("utf-8"))
    harden(install_path)
    harden(marker_path)

    if database is None:
        database = new_database(env, password)
        write_private(db_path, render({key: database[key] for key in DB_KEYS}).encode("utf-8"))
        if state == STATE_EXISTING:
            state = STATE_REPAIRED
    harden(db_path)

    if auth_key is None:
        write_private(auth_path, secrets.token_bytes(AUTH_KEY_BYTES))
        if state == STATE_EXISTING:
            state = STATE_REPAIRED
    harden(auth_path)

    return state


def root_argument(argv):
    """`--root <dir>` only; defaults to `/` so the real container paths are used."""
    root = DEFAULT_ROOT
    index = 0
    while index < len(argv):
        if argv[index] != "--root" or index + 1 >= len(argv):
            raise Usage("INSTALL_INIT_ARGUMENTS_INVALID")
        root = argv[index + 1]
        index += 2
    path = Path(root)
    if not path.is_absolute():
        raise Usage("INSTALL_INIT_ROOT_NOT_ABSOLUTE")
    return path


def main(argv=None, env=None, out=None, err=None):
    """Print exactly one status line; 0 when the state is usable, 2 on usage, 3 on refusal."""
    args = list(sys.argv[1:] if argv is None else argv)
    environment = dict(os.environ if env is None else env)
    output = sys.stdout if out is None else out
    failure_stream = sys.stderr if err is None else err
    if args in (["--help"], ["-h"]):
        print(USAGE, end="", file=output)
        return 0
    try:
        state = run(root_argument(args), environment)
    except Usage as refusal:
        print("INSTALL_INIT_USAGE reason=" + refusal.reason, file=failure_stream)
        return 2
    except Refused as refusal:
        print("INSTALL_INIT_REFUSED reason=" + refusal.reason, file=output)
        return 3
    except OSError as refusal:
        # A read-only or wrongly mounted volume: name it instead of printing a traceback into a
        # container log that an operator will only ever see once.
        print("INSTALL_INIT_FAILED reason=WRITE_REFUSED detail=" + str(refusal),
              file=failure_stream)
        return 2
    print("INSTALL_INIT_OK state=" + state, file=output)
    return 0


if __name__ == "__main__":
    sys.exit(main())
