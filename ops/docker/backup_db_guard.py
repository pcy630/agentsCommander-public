"""Hold the real container gate's database rows while a backup is assembled.

The guard proves only the database facts read under the lock. The caller must separately verify
the exact Docker database and stopped application identities and the signed host evidence, and must
stop other database clients and all host/container filesystem writers during the whole backup.
"""
from __future__ import annotations

import json
import hashlib
import http.client
import os
import posixpath
import queue
import re
import secrets
import socket
import stat
import subprocess
import threading
import time
from dataclasses import dataclass
from pathlib import Path
from urllib.parse import urlsplit

import opsutil
import format_compose

_IDENTIFIER = re.compile(r"[A-Za-z_][A-Za-z0-9_]{0,62}\Z")
_DEPLOYMENT_KEYS = ("installation_id", "deployment_id", "storage_id", "restore_epoch", "install_operation_id",
                    "trust_state", "registration_state", "current_registration", "maintenance_operation",
                    "deployment_epoch", "revision", "app_incarnation", "generation", "key_id", "host_ledger_id")
_HOLD_KEYS = ("operation_id", "old_registration_digest", "state", "revision", "intent_set_hash", "coverage")
_IDENTITY = {"installation.id": "installation_id", "deployment.id": "deployment_id", "storage.id": "storage_id",
             "restore.epoch": "restore_epoch", "install.operation": "install_operation_id"}
_DOCKER_NAME = re.compile(r"[a-zA-Z0-9][a-zA-Z0-9_.-]{0,127}\Z")
_DOCKER_ENGINE = re.compile(r"[0-9A-Za-z:_.-]{1,512}\Z")
_STARTED_AT = re.compile(r"[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9:.]+Z\Z")
_MAX_DOCKER_INFO = 4 * 1024 * 1024


def require_project_paths(paths, excluded_prefixes=()):
    """Require canonical container paths inside the data tree actually included in a backup.

    This check is purely POSIX path semantics; the caller must separately validate the actual
    mount and reject filesystem symlinks. The data root itself is refused because it contains
    excluded subtrees that would otherwise be silently omitted from a project rooted there.

    `excluded_prefixes` are the data-relative subtrees the caller's archive skips beyond `logs` and
    `helper-sockets`. A project may not overlap one of them in either direction: rooted inside it,
    its content would be omitted; rooted above it, part of its content would be. Only the named
    subtree is affected — the rest of that directory stays a valid project location, and a project
    that merely contains the same-shaped path below itself is untouched.
    """
    opsutil.require(isinstance(paths, list), "project paths are unavailable")
    root = "/var/lib/agentsmaster"
    excluded = (root + "/logs", root + "/helper-sockets") + tuple(
        root + "/" + "/".join(prefix) for prefix in excluded_prefixes)
    for path in paths:
        opsutil.require(isinstance(path, str) and bool(path) and path.startswith(root + "/") and
                        posixpath.normpath(path) == path and
                        not any(ord(character) < 32 or ord(character) == 127 for character in path) and
                        not any(path == prefix or path.startswith(prefix + "/") or prefix.startswith(path + "/")
                                for prefix in excluded),
                        "project path is outside the backup scope; handle it separately")


@dataclass(frozen=True)
class LocalDaemonBinding:
    context_name: str
    endpoint: str
    socket_device: int
    socket_inode: int
    engine_id: str


def _unix_endpoint(value):
    opsutil.require(isinstance(value, str) and value.startswith("unix:///") and
                    not any(character in value for character in ("%", "\\")) and
                    not any(ord(character) < 32 or ord(character) == 127 for character in value),
                    "Docker endpoint must be a local Unix socket")
    parsed = urlsplit(value)
    path = parsed.path
    opsutil.require(parsed.scheme == "unix" and not parsed.netloc and not parsed.query and not parsed.fragment and
                    path.startswith("/") and not path.startswith("//") and path != "/" and
                    posixpath.normpath(path) == path and value == "unix://" + path,
                    "Docker endpoint must be a local Unix socket")
    return path


def _engine_identity(info):
    opsutil.require(isinstance(info, dict), "Docker daemon identity unavailable")
    identity = info.get("ID") or ""
    if not isinstance(identity, str) or _DOCKER_ENGINE.fullmatch(identity) is None:
        seed = "|".join(str(info.get(key, "")) for key in ("Name", "ServerVersion", "DockerRootDir", "OperatingSystem"))
        opsutil.require(bool(seed.strip("|")), "Docker daemon identity unavailable")
        identity = "derived-" + hashlib.sha256(seed.encode("utf-8")).hexdigest()
    return identity


class _UnixHTTPConnection(http.client.HTTPConnection):
    def __init__(self, path, timeout):
        super().__init__("localhost", timeout=timeout)
        self.path = path

    def connect(self):
        self.sock = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        self.sock.settimeout(self.timeout)
        self.sock.connect(self.path)


def _probe_local_socket(path, timeout):
    """Read the same Docker API directly; refuse symlinks, non-sockets and unsafe permissions."""
    connection = None
    try:
        file_stat = os.lstat(path)
        opsutil.require(stat.S_ISSOCK(file_stat.st_mode) and not stat.S_ISLNK(file_stat.st_mode) and
                        not (file_stat.st_mode & stat.S_IWOTH), "Docker socket type or permissions unsafe")
        connection = _UnixHTTPConnection(path, timeout)
        result = queue.Queue(maxsize=1)

        def read_info():
            try:
                connection.request("GET", "/info")
                response = connection.getresponse()
                opsutil.require(response.status == 200, "local Docker socket did not return daemon information")
                raw = response.read(_MAX_DOCKER_INFO + 1)
                opsutil.require(len(raw) <= _MAX_DOCKER_INFO, "local Docker socket response too large")
                result.put((True, json.loads(raw)))
            except Exception as failure:
                result.put((False, failure))

        threading.Thread(target=read_info, daemon=True).start()
        try:
            ok, info = result.get(timeout=timeout)
        except queue.Empty as failure:
            try:
                if connection.sock is not None:
                    connection.sock.shutdown(socket.SHUT_RDWR)
            except (OSError, AttributeError):
                pass
            raise opsutil.Rejected("local Docker socket timed out") from failure
        if not ok:
            if isinstance(info, opsutil.Rejected):
                raise info
            raise opsutil.Rejected("local Docker socket unavailable") from info
        after = os.lstat(path)
        opsutil.require(stat.S_ISSOCK(after.st_mode) and not (after.st_mode & stat.S_IWOTH) and
                        (after.st_dev, after.st_ino) == (file_stat.st_dev, file_stat.st_ino),
                        "Docker socket changed during inspection")
        return file_stat.st_dev, file_stat.st_ino, info
    except (OSError, ValueError, http.client.HTTPException) as failure:
        raise opsutil.Rejected("local Docker socket unavailable") from failure
    finally:
        if connection is not None:
            connection.close()


def verify_local_daemon(*, run=opsutil.run, environ=None, _probe=None):
    """Verify Docker CLI and a local Unix socket identify the same daemon.

    Matching a local socket cannot detect a Unix socket forwarded to another machine; operators
    must control the daemon/socket and exclude such forwarding during backup or restore.
    """
    environment = dict(os.environ if environ is None else environ)
    host, selected = environment.get("DOCKER_HOST", ""), environment.get("DOCKER_CONTEXT", "")
    if host:
        _unix_endpoint(host)
    opsutil.require(not (host and selected), "DOCKER_HOST and DOCKER_CONTEXT cannot both be set")
    if selected:
        opsutil.require(_DOCKER_NAME.fullmatch(selected) is not None, "Docker context is invalid")

    def command(argv):
        code, out, _ = run(argv, timeout=30)
        opsutil.require(code == 0, "Docker context inspection failed")
        try:
            text = out.decode("utf-8", "strict") if isinstance(out, bytes) else out
        except UnicodeError as failure:
            raise opsutil.Rejected("Docker context response invalid") from failure
        opsutil.require(isinstance(text, str) and len(text.encode("utf-8")) <= _MAX_DOCKER_INFO,
                        "Docker context response invalid")
        return text

    def context():
        name = command(["docker", "context", "show"]).strip()
        opsutil.require(_DOCKER_NAME.fullmatch(name) is not None and (not selected or selected == name),
                        "active Docker context does not match configured context")
        try:
            documents = json.loads(command(["docker", "context", "inspect", name]))
        except (TypeError, ValueError) as failure:
            raise opsutil.Rejected("Docker context response invalid") from failure
        opsutil.require(isinstance(documents, list) and len(documents) == 1 and isinstance(documents[0], dict) and
                        documents[0].get("Name") == name, "Docker context response invalid")
        endpoints = documents[0].get("Endpoints")
        docker = endpoints.get("docker") if isinstance(endpoints, dict) else None
        endpoint = docker.get("Host") if isinstance(docker, dict) else None
        path = _unix_endpoint(endpoint)
        opsutil.require(not host or host == endpoint, "DOCKER_HOST does not match the active context")
        return name, endpoint, path

    def cli_engine():
        try:
            return _engine_identity(json.loads(command(["docker", "info", "--format", "{{json .}}"])))
        except (TypeError, ValueError) as failure:
            raise opsutil.Rejected("Docker daemon identity unavailable") from failure

    probe = _probe or _probe_local_socket
    name, endpoint, path = context()
    device, inode, info = probe(path, 10)
    engine = _engine_identity(info)
    opsutil.require(cli_engine() == engine, "Docker CLI is connected to a different daemon")
    opsutil.require(context() == (name, endpoint, path), "Docker context changed during inspection")
    after_device, after_inode, after_info = probe(path, 10)
    opsutil.require((after_device, after_inode) == (device, inode) and _engine_identity(after_info) == engine and
                    cli_engine() == engine, "Docker socket or daemon changed during inspection")
    if environ is None:
        opsutil.require(os.environ.get("DOCKER_HOST", "") == host and os.environ.get("DOCKER_CONTEXT", "") == selected,
                        "Docker environment changed during inspection")
    return LocalDaemonBinding(name, endpoint, device, inode, engine)


@dataclass(frozen=True)
class DatabaseBinding:
    container_id: str
    started_at: str
    restart_count: int
    pid: int
    image: str
    engine_id: str
    app_container_id: str
    network_id: str
    project: str
    config_source: str
    data_source: str


def verify_db_binding(app_container_id, db_container_name, install_dir, *, run=opsutil.run):
    """Prove that the stopped app's sole Compose network resolves `db` to this running DB.

    Call before and after backup and compare both immutable observations. Other Docker/network/DB
    clients can bypass this check; the operator must exclude such writers throughout the window.
    """
    opsutil.require(opsutil.is_hex64(app_container_id), "invalid application container identity")
    opsutil.require(isinstance(db_container_name, str) and _DOCKER_NAME.fullmatch(db_container_name) and
                    not opsutil.is_hex64(db_container_name),
                    "invalid database container name")
    try:
        root = Path(install_dir)
        opsutil.require(root.is_absolute() and root.is_dir() and not root.is_symlink(),
                        "installation path is invalid")
        sources = {}
        for name in ("config", "data"):
            path = root / name
            opsutil.require(path.is_dir() and not path.is_symlink(), "installation mount is invalid")
            sources[name] = path.resolve(strict=True)
    except (OSError, TypeError, ValueError) as failure:
        raise opsutil.Rejected("installation path is invalid") from failure

    def checked(argv):
        code, out, _ = run(argv, timeout=30)
        opsutil.require(code == 0, "Docker database binding inspection failed")
        try:
            return out.decode("utf-8", "strict") if isinstance(out, bytes) else out
        except UnicodeError as failure:
            raise opsutil.Rejected("Docker database binding response invalid") from failure

    def engine():
        value = checked(["docker", "info", "--format", "{{.ID}}"]).strip()
        opsutil.require(_DOCKER_ENGINE.fullmatch(value) is not None, "Docker engine identity unavailable")
        return value

    def inspect(argv):
        try:
            result = json.loads(checked(argv))
        except (TypeError, ValueError) as failure:
            raise opsutil.Rejected("Docker database binding response invalid") from failure
        opsutil.require(isinstance(result, list) and len(result) == 1 and isinstance(result[0], dict),
                        "Docker database binding response invalid")
        return result[0]

    def container(ref):
        document = inspect(["docker", "inspect", "--type", "container", ref])
        opsutil.require(opsutil.is_hex64(document.get("Id")), "Docker container identity invalid")
        if opsutil.is_hex64(ref):
            opsutil.require(document["Id"] == ref, "Docker container identity changed")
        return document

    def labels(document):
        config = document.get("Config")
        value = config.get("Labels") if isinstance(config, dict) else None
        opsutil.require(isinstance(value, dict), "container Compose labels missing")
        return value

    def networks(document):
        settings = document.get("NetworkSettings")
        value = settings.get("Networks") if isinstance(settings, dict) else None
        opsutil.require(isinstance(value, dict) and len(value) == 1, "one private Compose network is required")
        name, network = next(iter(value.items()))
        opsutil.require(isinstance(name, str) and isinstance(network, dict) and
                        opsutil.is_hex64(network.get("NetworkID")), "container network identity invalid")
        return name, network

    before_engine = engine()
    app, database = container(app_container_id), container(db_container_name)
    opsutil.require(database.get("Name") == "/" + db_container_name,
                    "database container name mismatch")
    app_labels, db_labels = labels(app), labels(database)
    project = app_labels.get("com.docker.compose.project")
    opsutil.require(isinstance(project, str) and _DOCKER_NAME.fullmatch(project) is not None and
                    app_labels.get("com.docker.compose.service") == "app" and
                    db_labels.get("com.docker.compose.project") == project and
                    db_labels.get("com.docker.compose.service") == "db", "container Compose identity mismatch")
    state, db_state = app.get("State"), database.get("State")
    opsutil.require(isinstance(state, dict) and state.get("Running") is False and
                    state.get("Status") in ("exited", "dead"), "application is not stopped")
    opsutil.require(isinstance(db_state, dict) and db_state.get("Running") is True and
                    db_state.get("Status") == "running" and type(db_state.get("Pid")) is int and
                    db_state["Pid"] > 0, "database container is not running")
    mounts = app.get("Mounts")
    opsutil.require(isinstance(mounts, list) and all(isinstance(item, dict) for item in mounts),
                    "application mounts unavailable")
    format_registry = format_compose.read_registration(install_dir)
    format_compose.require_mount_pin(install_dir,format_registry)
    format_mounts = [m for m in mounts if m.get("Destination") == format_compose.MOUNT]
    if format_registry is not None:
        app_env = app.get("Config", {}).get("Env") or []
        opsutil.require(len(format_mounts) == 1 and format_compose.mounted(format_registry, format_mounts[0])
                        and [v for v in app_env if v.startswith("AGENTSMASTER_FORMAT_FILE=")] ==
                            ["AGENTSMASTER_FORMAT_FILE=" + format_registry["file"]],
                        "registered external format ledger mount or application input is missing")
    for mount in mounts:
        destination = mount.get("Destination")
        opsutil.require(isinstance(destination, str) and destination.startswith("/") and
                        posixpath.normpath(destination) == destination, "application mount path invalid")
        opsutil.require(not any(destination.startswith(prefix + "/")
                                for prefix in ("/etc/agentsmaster", "/var/lib/agentsmaster")),
                        "nested application installation mount is not backed up")
        if destination == "/run/agentsmaster-pg-volume":
            pg_sources = [item.get("Source") for item in database.get("Mounts", [])
                          if item.get("Type") == "bind" and item.get("Destination") == "/var/lib/postgresql/data"]
            volume_name = project + "_pg-capacity-source"
            requests = [item for item in app.get("HostConfig", {}).get("Mounts", [])
                        if item.get("Target") == destination]
            opsutil.require(len(pg_sources) == 1 and isinstance(pg_sources[0], str) and
                            mount.get("Type") == "volume" and mount.get("RW") is False and
                            mount.get("Name") == volume_name and len(requests) == 1 and
                            requests[0].get("Source") == volume_name and requests[0].get("ReadOnly") is True and
                            requests[0].get("VolumeOptions", {}).get("Subpath") == "PG_VERSION",
                            "inbox volume probe must expose only the PostgreSQL version file")
            volume = inspect(["docker", "inspect", "--type", "volume", volume_name])
            opsutil.require(volume.get("Name") == volume_name and volume.get("Driver") == "local" and
                            volume.get("Options") == {"type": "none", "o": "bind", "device": pg_sources[0]},
                            "inbox volume probe must reference the same PostgreSQL data mount")
            continue
        if destination == format_compose.MOUNT and format_compose.mounted(format_registry, mount):
            continue
        opsutil.require(mount.get("Type") == "tmpfs" or
                        (mount.get("Type") == "bind" and destination in
                         ("/etc/agentsmaster", "/var/lib/agentsmaster")),
                        "additional persistent mount requires a separate backup")
    for name, destination, writable in (("config", "/etc/agentsmaster", False),
                                         ("data", "/var/lib/agentsmaster", True)):
        matches = [item for item in mounts if item.get("Destination") == destination]
        opsutil.require(len(matches) == 1, "application installation mount mismatch")
        mount = matches[0]
        source = mount.get("Source")
        opsutil.require(mount.get("Type") == "bind" and mount.get("RW") is writable and
                        isinstance(source, str) and bool(source), "application installation mount mismatch")
        path = Path(source)
        opsutil.require(path.is_absolute() and Path(os.path.normpath(source)) == sources[name],
                        "application installation mount mismatch")
    started_at, restarts, image = db_state.get("StartedAt"), database.get("RestartCount"), database.get("Image")
    opsutil.require(isinstance(started_at, str) and _STARTED_AT.fullmatch(started_at) is not None and
                    not started_at.startswith("0001-") and type(restarts) is int and restarts >= 0 and
                    isinstance(image, str) and image.startswith("sha256:") and opsutil.is_hex64(image[7:]),
                    "database container identity invalid")
    app_net_name, app_net = networks(app)
    db_net_name, db_net = networks(database)
    if format_registry is not None:
        opsutil.require(db_net.get("IPAddress") == format_registry["address"],
                        "registered database bridge endpoint changed")
    net_id = app_net["NetworkID"]
    opsutil.require(db_net_name == app_net_name and db_net["NetworkID"] == net_id,
                    "application and database networks differ")
    aliases = db_net.get("Aliases")
    opsutil.require(isinstance(aliases, list) and "db" in aliases, "database network alias missing")
    network = inspect(["docker", "network", "inspect", net_id])
    net_labels, members = network.get("Labels"), network.get("Containers")
    opsutil.require(network.get("Id") == net_id and network.get("Name") == app_net_name and
                    isinstance(net_labels, dict) and net_labels.get("com.docker.compose.project") == project and
                    isinstance(members, dict) and database["Id"] in members,
                    "database network membership mismatch")
    # Docker DNS may resolve the same alias to more than one active endpoint. Inspect every live
    # endpoint instead of assuming that a container named by the operator owns the `db` alias.
    for peer_id in members:
        opsutil.require(opsutil.is_hex64(peer_id), "network peer identity invalid")
        peer = database if peer_id == database["Id"] else container(peer_id)
        peer_name, peer_network = networks(peer)
        peer_aliases = peer_network.get("Aliases") or []
        opsutil.require(peer_name == app_net_name and peer_network["NetworkID"] == net_id and
                        isinstance(peer_aliases, list) and all(isinstance(item, str) for item in peer_aliases),
                        "network peer aliases unavailable")
        peer_container_name = str(peer.get("Name") or "").lstrip("/")
        if peer_id != database["Id"]:
            opsutil.require("db" not in peer_aliases and peer_container_name != "db",
                            "database network alias is ambiguous")
    opsutil.require(engine() == before_engine, "Docker engine changed during database inspection")
    return DatabaseBinding(database["Id"], started_at, restarts, db_state["Pid"], image, before_engine,
                           app_container_id, net_id, project, str(sources["config"]), str(sources["data"]))


class BackupDbGuard:
    """A single interactive psql transaction. check() is mandatory before publication.

    `pg_container_id` is an immutable full Docker container ID previously inspected by the caller.
    All values are validated locally; caller-supplied values never enter SQL text.
    """
    def __init__(self, pg_container_id, pg_user, pg_database, schema, identity, operation, registration,
                 *, expected_schema_version, timeout=20, _command=None, lock_role=None):
        opsutil.require(opsutil.is_hex64(pg_container_id), "invalid database container identity")
        for value in (pg_user, pg_database, schema):
            opsutil.require(isinstance(value, str) and _IDENTIFIER.fullmatch(value) is not None,
                            "unsupported database identifier")
        opsutil.require(opsutil.is_hex64(operation) and opsutil.is_hex64(registration),
                        "invalid maintenance identity")
        opsutil.require(isinstance(identity, dict) and all(isinstance(identity.get(k), str) and identity[k]
                                                          for k in _IDENTITY), "installation identity is incomplete")
        opsutil.require(type(expected_schema_version) is int and 0 < expected_schema_version <= 2_147_483_647,
                        "invalid expected schema version")
        opsutil.require(isinstance(timeout, (int, float)) and 0 < timeout <= 300, "invalid database timeout")
        opsutil.require(lock_role is None or (isinstance(lock_role, str) and _IDENTIFIER.fullmatch(lock_role)), "database lock role is invalid")
        self.lock_role = lock_role
        self.database, self.schema = pg_database, schema
        self.identity, self.operation, self.registration = dict(identity), operation, registration
        self.expected_schema_version = expected_schema_version
        self.timeout = float(timeout)
        self.command = _command or ["docker", "exec", "-i", pg_container_id, "psql", "-X", "-qAt",
                                    "-v", "ON_ERROR_STOP=1", "--username=" + pg_user, "--dbname=" + pg_database]
        self.process = None
        self.snapshot = None
        self._lines = queue.Queue()

    def __enter__(self):
        try:
            self.process = subprocess.Popen(self.command, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                            stderr=subprocess.DEVNULL, text=True, encoding="utf-8", bufsize=1)
            threading.Thread(target=self._read_lines, daemon=True).start()
            role = 'SET LOCAL ROLE "' + self.lock_role + '";\n' if self.lock_role else ''
            self._request("BEGIN;\nSET LOCAL lock_timeout = '15s';\n" + role + self._lock_rows() +
                          'LOCK TABLE "' + self.schema + '".flyway_schema_history IN SHARE MODE;\n' +
                          'LOCK TABLE "' + self.schema + '".project IN SHARE MODE;\n' + self._query())
            return self
        except OSError as failure:
            self._terminate()
            raise opsutil.Rejected("database lock session unavailable") from failure
        except Exception:
            self._terminate()
            raise

    def _read_lines(self):
        try:
            for line in self.process.stdout:
                self._lines.put(line.rstrip("\r\n"))
        finally:
            self._lines.put(None)

    def _query(self):
        schema = '"' + self.schema + '"'
        deployment = ", ".join(_DEPLOYMENT_KEYS)
        hold = ", ".join(_HOLD_KEYS)
        role_fact = "'effective_lock_role',current_user," if self.lock_role else ""
        return ("SELECT json_build_object('database',current_database()," + role_fact +
                "'deployment',(SELECT row_to_json(d) FROM (SELECT " + deployment + " FROM " + schema +
                ".container_deployment WHERE id=1) d),"
                "'maintenance',(SELECT row_to_json(m) FROM (SELECT " + hold + " FROM " + schema +
                ".container_maintenance WHERE operation_id=(SELECT maintenance_operation FROM " + schema +
                ".container_deployment WHERE id=1)) m),"
                "'schema_version',(SELECT COALESCE(MAX(CAST(version AS integer)),0) FROM " + schema +
                ".flyway_schema_history WHERE success AND version IS NOT NULL),"
                "'schema_failed_count',(SELECT COUNT(*) FROM " + schema +
                ".flyway_schema_history WHERE NOT success),"
                "'project_paths',(SELECT COALESCE(json_agg(canonical_directory ORDER BY canonical_directory),"
                "'[]'::json) FROM " + schema + ".project))::text;\n")

    def _lock_rows(self):
        # The application always acquires deployment before maintenance. Preserve that order;
        # PostgreSQL does not guarantee the evaluation order of independent SELECT expressions.
        schema = '"' + self.schema + '"'
        return ("DO $guard$ BEGIN PERFORM id FROM " + schema +
                ".container_deployment WHERE id=1 FOR UPDATE; PERFORM operation_id FROM " + schema +
                ".container_maintenance WHERE operation_id=(SELECT maintenance_operation FROM " + schema +
                ".container_deployment WHERE id=1) FOR UPDATE; END $guard$;\n")

    def _request(self, sql, *, expect_snapshot=True):
        token = "AM_BACKUP_" + secrets.token_hex(16)
        try:
            opsutil.require(self.process is not None and self.process.poll() is None,
                            "database lock session is not running")
            self.process.stdin.write(sql + "\\echo " + token + "\n")
            self.process.stdin.flush()
            deadline = time.monotonic() + self.timeout
            response = []
            while True:
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    raise opsutil.Rejected("database lock session timed out")
                try:
                    line = self._lines.get(timeout=remaining)
                except queue.Empty as failure:
                    raise opsutil.Rejected("database lock session timed out") from failure
                opsutil.require(line is not None, "database lock session disconnected")
                if line == token:
                    break
                opsutil.require(len(response) < 2 and len(line) <= 65536, "invalid database lock response")
                response.append(line)
            if expect_snapshot:
                opsutil.require(len(response) == 1, "invalid database lock response")
                try:
                    body = json.loads(response[0])
                except ValueError as failure:
                    raise opsutil.Rejected("invalid database lock response") from failure
                self._verify(body)
            else:
                opsutil.require(not response, "unexpected database lock response")
        except (OSError, BrokenPipeError, ValueError) as failure:
            raise opsutil.Rejected("database lock session unavailable") from failure

    def _verify(self, body):
        opsutil.require(isinstance(body, dict) and body.get("database") == self.database,
                        "database identity mismatch")
        opsutil.require(type(body.get("schema_version")) is int and
                        body["schema_version"] == self.expected_schema_version and
                        type(body.get("schema_failed_count")) is int and body["schema_failed_count"] == 0,
                        "database schema version mismatch or failed migration")
        require_project_paths(body.get("project_paths"))
        deployment, hold = body.get("deployment"), body.get("maintenance")
        opsutil.require(isinstance(deployment, dict) and isinstance(hold, dict), "maintenance hold missing")
        for local, column in _IDENTITY.items():
            opsutil.require(deployment.get(column) == self.identity[local], "installation identity mismatch")
        opsutil.require(deployment.get("trust_state") == "PINNED" and
                        deployment.get("registration_state") == "COMMITTED" and
                        deployment.get("current_registration") == self.registration and
                        deployment.get("maintenance_operation") == self.operation,
                        "deployment is not frozen for this registration")
        opsutil.require(hold.get("state") == "ACTIVE" and hold.get("operation_id") == self.operation and
                        hold.get("old_registration_digest") == self.registration,
                        "matching active maintenance hold required")
        opsutil.require(all(k in deployment for k in _DEPLOYMENT_KEYS) and all(k in hold for k in _HOLD_KEYS),
                        "database lock response incomplete")
        current = {"database": body["database"], "deployment": deployment, "maintenance": hold,
                   "schema_version": body["schema_version"], "schema_failed_count": body["schema_failed_count"],
                   "project_paths": body["project_paths"]}
        if self.lock_role is not None:
            opsutil.require(body.get("effective_lock_role") == self.lock_role, "backup effective lock role changed")
            current["effective_lock_role"] = body["effective_lock_role"]
        if self.snapshot is None:
            self.snapshot = current
        else:
            opsutil.require(current == self.snapshot, "database maintenance state changed during backup")

    def check(self):
        self._request(self._query())

    def __exit__(self, exc_type, exc, traceback):
        if exc_type is not None:
            try:
                self._request("ROLLBACK;\n", expect_snapshot=False)
            except opsutil.Rejected:
                pass
            finally:
                self._terminate()
            return False
        try:
            self.check()
            self._request("COMMIT;\n", expect_snapshot=False)
            self.process.stdin.close()
            try:
                code = self.process.wait(timeout=self.timeout)
            except subprocess.TimeoutExpired as failure:
                raise opsutil.Rejected("database lock session did not close") from failure
            opsutil.require(code == 0, "database lock session failed to commit")
        finally:
            self._terminate()
        return False

    def _terminate(self):
        if self.process is None:
            return
        if self.process.stdin is not None and not self.process.stdin.closed:
            try:
                self.process.stdin.close()
            except OSError:
                pass
        if self.process.poll() is None:
            self.process.terminate()
            try:
                self.process.wait(timeout=2)
            except subprocess.TimeoutExpired:
                self.process.kill()
                self.process.wait(timeout=2)
        if self.process.stdout is not None:
            self.process.stdout.close()
