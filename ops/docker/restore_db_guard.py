"""Identify the running database bound to a fresh restore target.

The returned immutable observation must be rechecked across restore phases. Docker must be the
local daemon; identical source path strings on a remote host do not prove the same filesystem.
"""

from dataclasses import dataclass
from datetime import datetime
import json
import os
import posixpath
from pathlib import Path
import re

import opsutil
import backup_db_guard

_PROJECT = re.compile(r"[a-z0-9][a-z0-9_-]{0,127}\Z")
_NAME = re.compile(r"[a-zA-Z0-9][a-zA-Z0-9_.-]{0,127}\Z")
_TIMESTAMP = re.compile(r"[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(?:\.[0-9]{1,9})?Z\Z")
_PGDATA = "/var/lib/postgresql/data"
_DB_IDENTIFIER = re.compile(r"[A-Za-z_][A-Za-z0-9_]{0,62}\Z")

# A new PostgreSQL database may contain public and the default plpgsql extension, but no user
# schemas or objects. Fail closed on every unrecognised response or catalogue permission failure.
_PUBLIC_OBJECTS = (("pg_class", "relnamespace"), ("pg_proc", "pronamespace"),
                   ("pg_type", "typnamespace"), ("pg_operator", "oprnamespace"),
                   ("pg_collation", "collnamespace"), ("pg_conversion", "connamespace"),
                   ("pg_opclass", "opcnamespace"), ("pg_opfamily", "opfnamespace"),
                   ("pg_statistic_ext", "stxnamespace"), ("pg_ts_config", "cfgnamespace"),
                   ("pg_ts_dict", "dictnamespace"), ("pg_ts_parser", "prsnamespace"),
                   ("pg_ts_template", "tmplnamespace"))
_DATABASE_OBJECTS = ("pg_event_trigger", "pg_foreign_data_wrapper", "pg_foreign_server",
                     "pg_publication", "pg_subscription", "pg_largeobject_metadata", "pg_default_acl")


def _empty_database_query():
    sources = ["SELECT 1 FROM pg_catalog.pg_namespace n WHERE n.nspname NOT IN "
               "('pg_catalog','information_schema','pg_toast','public') "
               "AND n.nspname !~ '^pg_(temp|toast_temp)_[0-9]+$'"]
    sources += ["SELECT 1 FROM pg_catalog." + table + " x JOIN pg_catalog.pg_namespace n ON n.oid=x." + column +
                " WHERE n.nspname='public'" for table, column in _PUBLIC_OBJECTS]
    sources += ["SELECT 1 FROM pg_catalog." + table for table in _DATABASE_OBJECTS]
    sources += ["SELECT 1 FROM pg_catalog.pg_extension e JOIN pg_catalog.pg_namespace n ON n.oid=e.extnamespace "
                "WHERE e.extname<>'plpgsql' OR n.nspname<>'pg_catalog'",
                "SELECT 1 FROM pg_catalog.pg_language WHERE lanname NOT IN ('internal','c','sql','plpgsql')",
                "SELECT 1 FROM pg_catalog.pg_cast WHERE oid>=16384",
                "SELECT 1 FROM pg_catalog.pg_transform WHERE oid>=16384"]
    return "SELECT CASE WHEN EXISTS (" + " UNION ALL ".join(sources) + ") THEN 'not_empty' ELSE 'empty' END"


def verify_database_empty(container_id, pg_user, pg_database, *, run=opsutil.run):
    """Refuse any existing application database objects before a destructive restore.

    This is a point-in-time inspection, not a lock against arbitrary clients. The operator must
    prevent other database clients from connecting and writing throughout finalization.
    """
    opsutil.require(opsutil.is_hex64(container_id), "restore database container ID invalid")
    opsutil.require(isinstance(pg_user, str) and _DB_IDENTIFIER.fullmatch(pg_user) and
                    isinstance(pg_database, str) and _DB_IDENTIFIER.fullmatch(pg_database),
                    "restore database identifiers invalid")
    command = ["docker", "exec", container_id, "psql", "-X", "-qAt", "-v", "ON_ERROR_STOP=1",
               "--username=" + pg_user, "--dbname=" + pg_database, "-c", _empty_database_query()]
    code, output, _ = run(command, timeout=30)
    opsutil.require(code == 0, "restore target database could not be inspected")
    try:
        result = output.decode("utf-8", "strict") if isinstance(output, bytes) else output
    except UnicodeError as failure:
        raise opsutil.Rejected("restore target database inspection invalid") from failure
    opsutil.require(isinstance(result, str) and result.strip() == "empty",
                    "restore target database is not empty or could not be verified")


@dataclass(frozen=True)
class RestoreDatabase:
    container_id: str
    started_at: str
    restart_count: int
    pid: int
    image: str
    engine_id: str
    project: str
    name: str
    source: str
    daemon: backup_db_guard.LocalDaemonBinding


def verify_restore_database(target, pg_container_name, *, project, run=opsutil.run):
    """Identify an existing DB whose PGDATA mount is exactly ``target/db``.

    Caller must supply the intended Compose project from the prepared restore plan and ensure
    that the target was fresh before starting the DB. A matching mount alone does not prove an
    already-populated data directory is safe to overwrite. Caller must prevent concurrent Docker
    manipulation and external database clients; identity rechecks detect, but cannot prevent, an
    out-of-band replacement.
    """
    opsutil.require(isinstance(project, str) and _PROJECT.fullmatch(project), "restore project is invalid")
    opsutil.require(isinstance(pg_container_name, str) and _NAME.fullmatch(pg_container_name) and
                    not opsutil.is_hex64(pg_container_name), "restore database container name is invalid")
    try:
        root = Path(target)
        path = root / "db"
        opsutil.require(root.is_absolute() and root.is_dir() and not root.is_symlink() and
                        path.is_dir() and not path.is_symlink(), "restore database directory is invalid")
        source = str(path.resolve(strict=True))
    except (TypeError, OSError, ValueError) as failure:
        raise opsutil.Rejected("restore database directory is invalid") from failure

    def checked(args):
        code, output, _ = run(args, timeout=30)
        opsutil.require(code == 0, "restore database inspection failed")
        try:
            return output.decode("utf-8", "strict") if isinstance(output, bytes) else output
        except UnicodeError as failure:
            raise opsutil.Rejected("restore database inspection response invalid") from failure

    def inspect(ref):
        try:
            docs = json.loads(checked(["docker", "inspect", "--type", "container", ref]))
        except (ValueError, TypeError) as failure:
            raise opsutil.Rejected("restore database inspect response invalid") from failure
        opsutil.require(isinstance(docs, list) and len(docs) == 1 and isinstance(docs[0], dict),
                        "restore database inspect response invalid")
        return docs[0]

    def require_only_database(container_id):
        raw = checked(["docker", "ps", "--quiet", "--no-trunc", "--filter",
                       "label=com.docker.compose.project=" + project])
        running = [line.strip() for line in raw.splitlines() if line.strip()]
        opsutil.require(len(running) == 1 and opsutil.is_hex64(running[0]) and running[0] == container_id,
                        "only the restore database may run in the Compose project")

    def parse(document, daemon):
        identifier = document.get("Id")
        opsutil.require(opsutil.is_hex64(identifier), "restore database ID invalid")
        name = document.get("Name")
        opsutil.require(isinstance(name, str) and name == "/" + pg_container_name,
                        "restore database container name mismatch")
        config = document.get("Config")
        labels = config.get("Labels") if isinstance(config, dict) else None
        env = config.get("Env") if isinstance(config, dict) else None
        opsutil.require(isinstance(labels, dict) and labels.get("com.docker.compose.project") == project and
                        labels.get("com.docker.compose.service") == "db", "restore database project mismatch")
        opsutil.require(isinstance(env, list) and all(isinstance(item, str) for item in env) and
                        [item for item in env if item.startswith("PGDATA=")] == ["PGDATA=" + _PGDATA],
                        "restore database PGDATA mismatch")
        state = document.get("State")
        opsutil.require(isinstance(state, dict) and state.get("Running") is True and
                        state.get("Status") == "running" and type(state.get("Pid")) is int and state["Pid"] > 0,
                        "restore database is not running")
        started = state.get("StartedAt")
        opsutil.require(isinstance(started, str) and _TIMESTAMP.fullmatch(started) and
                        not started.startswith("0001-"), "restore database start time invalid")
        try:
            datetime.fromisoformat(started[:-1] + "+00:00")
        except ValueError as failure:
            raise opsutil.Rejected("restore database start time invalid") from failure
        restarts, image = document.get("RestartCount"), document.get("Image")
        opsutil.require(type(restarts) is int and restarts >= 0 and isinstance(image, str) and
                        image.startswith("sha256:") and opsutil.is_hex64(image[7:]),
                        "restore database runtime identity invalid")
        mounts = document.get("Mounts")
        opsutil.require(isinstance(mounts, list) and all(isinstance(mount, dict) for mount in mounts),
                        "restore database mounts invalid")
        matches = []
        for mount in mounts:
            destination = mount.get("Destination")
            opsutil.require(isinstance(destination, str) and destination.startswith("/") and
                            posixpath.normpath(destination) == destination, "restore database mount path invalid")
            opsutil.require(not destination.startswith(_PGDATA + "/"), "nested database mount is refused")
            if destination == _PGDATA:
                matches.append(mount)
        opsutil.require(len(matches) == 1, "restore database mount is not unique")
        mount = matches[0]
        mount_source = mount.get("Source")
        opsutil.require(mount.get("Type") == "bind" and mount.get("RW") is True and
                        isinstance(mount_source, str) and bool(mount_source), "restore database mount mismatch")
        try:
            actual = Path(mount_source)
            opsutil.require(actual.is_absolute() and not actual.is_symlink() and
                            str(actual.resolve(strict=True)) == source and
                            str(Path(os.path.normpath(mount_source))) == source, "restore database mount mismatch")
        except (OSError, ValueError) as failure:
            raise opsutil.Rejected("restore database mount mismatch") from failure
        return RestoreDatabase(identifier, started, restarts, state["Pid"], image, daemon.engine_id,
                               project, pg_container_name, source, daemon)

    local_daemon = backup_db_guard.verify_local_daemon(run=run)
    by_name = parse(inspect(pg_container_name), local_daemon)
    require_only_database(by_name.container_id)
    by_id = parse(inspect(by_name.container_id), local_daemon)
    opsutil.require(by_name == by_id and backup_db_guard.verify_local_daemon(run=run) == local_daemon,
                    "restore database identity changed during inspection")
    require_only_database(by_name.container_id)
    return by_name
