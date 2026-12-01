"""Guarded offline backup of one installation.

The application must first be stopped and certified. Signed stop evidence, local Docker binding
and the active database maintenance hold are checked while the host and database locks are held.
The operator must stop all other database clients and host/container filesystem writers; those
external writes cannot be prevented by these guards. The bundle contains:

* the database (the only product state),
* projects and attachments,
* the CLI home, so the operator's CLI login survives a restore,
* the private configuration, including the 32-byte authentication key without which no stored
  administrator credential, TOTP secret or recovery code can ever be decrypted again,
* the host ledger and signing key, when the host directory is supplied, so a restore keeps the
  host's own continuity instead of inventing a new one.

Logs are excluded by default: they are large, and losing them changes no product fact.
"""

from __future__ import annotations

import argparse
import dataclasses
import os
import stat
import sys
import tarfile
import tempfile
from urllib.parse import urlsplit
from pathlib import Path, PurePosixPath

import opsutil
import offline_roles
import backup_db_guard
import format_compose
import backup_host_guard
from install.layout import release_schema_version

FORMAT = opsutil.MANIFEST_FORMAT
IDENTITY_KEYS = ("installation.id", "deployment.id", "storage.id", "restore.epoch", "install.operation")
REQUIRED_ARTIFACTS = ("db.dump", "config.tar.gz", "data.tar.gz")
DATA_DIRECTORIES = ("projects", "attachments", "cli-home", "helper-state", "helper-sockets", "live", "logs")

# Runtime scratch below a directory the bundle must otherwise keep. The codex CLI stages argv[0]
# symlinks in `$HOME/.codex/tmp/arg0/<random>/` on every run; each one points at an absolute path
# inside the image (`/opt/cli/node_modules/...`), and the CLI recreates them at the next start.
# Archiving them would ship links that mean nothing on a restored host, so the staging subtree is
# skipped: the rest of `cli-home` (the login state the operator keeps) is archived as before.
DATA_EXCLUSION_PREFIXES = (("cli-home", ".codex", "tmp", "arg0"),)


def manifest_path(bundle):
    return Path(bundle) / "manifest.json"


def create(install_dir, output_dir, release_id, schema_version, frozen_operation, host_root=None,
           pg_container="db", pg_user="postgres", pg_database="agentsmaster", run=opsutil.run,
           include_logs=False, *, pg_bootstrap=None, pg_installer=None):
    install_dir = Path(install_dir)
    opsutil.require(host_root is not None, "host ledger and stop evidence are required")
    host_root = Path(host_root)
    opsutil.require(opsutil.is_hex64(frozen_operation), "a frozen maintenance operation id is required")
    opsutil.require(install_dir.is_dir() and not install_dir.is_symlink(), "install directory missing")
    opsutil.require(host_root.is_dir() and not host_root.is_symlink(), "host ledger directory missing")
    config = install_dir / "config"
    data = install_dir / "data"
    opsutil.require(config.is_dir() and data.is_dir() and not config.is_symlink() and not data.is_symlink(),
                    "install directory is incomplete")
    resolved_install, resolved_host, resolved_output = (p.resolve() for p in (install_dir, host_root, Path(output_dir)))
    output = Path(output_dir)
    opsutil.require(output.is_dir() and not output.is_symlink(), "backup output directory must already exist")
    opsutil.require_private(output, "backup output directory")
    opsutil.require(not (resolved_host == resolved_install or resolved_install in resolved_host.parents
                         or resolved_host in resolved_install.parents), "host ledger must be outside installation")
    opsutil.require(not (resolved_output == resolved_install or resolved_install in resolved_output.parents
                         or resolved_output == resolved_host or resolved_host in resolved_output.parents),
                    "backup output must be outside installation and host ledger")

    properties = opsutil.read_properties(config / "install.properties")
    opsutil.require(set(IDENTITY_KEYS).issubset(properties), "install.properties is incomplete")
    auth_key = config / "auth.key"
    opsutil.require(auth_key.is_file() and not auth_key.is_symlink() and auth_key.stat().st_size == 32,
                    "the authentication key is missing or not 32 bytes")
    opsutil.require((config / "db.properties").is_file(), "database configuration is missing")
    opsutil.require((config / "trust-public.pem").is_file(), "the trusted public key is missing")

    db_path = config / "db.properties"
    opsutil.require(not db_path.is_symlink(), "database configuration must not be a symlink")
    db = opsutil.read_properties(db_path)
    url = db.get("url", "")
    opsutil.require(url.startswith("jdbc:postgresql://"), "unsupported database URL")
    try:
        parsed = urlsplit(url[5:])
        port = parsed.port
    except ValueError as failure:
        raise opsutil.Rejected("unsupported database URL") from failure
    opsutil.require(parsed.hostname == "db" and port == 5432 and parsed.path == "/" + pg_database
                    and db.get("username") == pg_user,
                    "database arguments do not match installation configuration")
    schema = db.get("schema")
    opsutil.require(schema, "database schema is missing")
    opsutil.require(isinstance(schema_version, int) and not isinstance(schema_version, bool)
                    and schema_version > 0, "schema version must be a positive integer")

    daemon = backup_host_guard.docker_host.Docker()
    format_registry = format_compose.read_registration(install_dir)
    offline = None
    if pg_bootstrap is not None or pg_installer is not None:
        opsutil.require(format_registry is not None and pg_bootstrap is not None and pg_installer is not None,
                        "registered format backup and both offline roles are required")
        opsutil.require(schema_version == int(release_schema_version()), "offline backup requires the installed release schema")
        offline = offline_roles.policy(pg_bootstrap, pg_installer)
    try:
        with backup_host_guard.ledger.Ledger(host_root).locked(), format_compose.locked(format_registry):
            local_daemon = backup_db_guard.verify_local_daemon()
            stop = backup_host_guard.verify_stopped(install_dir, host_root, frozen_operation, docker=daemon)
            opsutil.require(local_daemon.engine_id == stop.engine_id, "local Docker engine mismatch")
            database = backup_db_guard.verify_db_binding(stop.container_id, pg_container, install_dir)
            opsutil.require(database.engine_id == stop.engine_id, "database Docker engine mismatch")
            if offline is not None:
                offline_roles.validate_database(database.container_id, pg_database, schema, format_registry, offline, run=run)
            with backup_db_guard.BackupDbGuard(database.container_id, offline["bootstrap"] if offline else pg_user, pg_database, schema,
                    properties, frozen_operation, stop.old_registration_digest, expected_schema_version=schema_version,
                    lock_role=offline["installer"] if offline else None) as lock:
                _match_evidence(lock.snapshot, stop)
                format_reference = format_compose.checkpoint(install_dir,database.container_id,pg_user,
                    frozen_operation,resolved_output,resolved_host,run=run)
                _require_archived_projects(data, lock.snapshot["project_paths"])
                exclude = ("helper-sockets",) if include_logs else ("logs", "helper-sockets")
                for root in (config, host_root):
                    _reject_links(root)
                _reject_links(data, exclude=exclude, prefixes=DATA_EXCLUSION_PREFIXES)
                staging = Path(tempfile.mkdtemp(prefix=".incomplete-backup-", dir=output))
                dump = staging / "db.dump"
                code, payload, error = run(["docker", "exec", database.container_id, "pg_dump", "-U", pg_user,
                                            "-Fc", pg_database])
                opsutil.require(code == 0, "pg_dump failed: " + _first_line(error))
                dump.write_bytes(payload)
                if os.name == "posix":
                    os.chmod(dump, 0o600)
                opsutil.require(dump.stat().st_size > 0, "pg_dump produced an empty file")
                opsutil.archive(config, staging / "config.tar.gz")
                opsutil.archive(data, staging / "data.tar.gz", exclude=exclude, exclude_root_only=True,
                                exclude_prefixes=DATA_EXCLUSION_PREFIXES)
                # The lock is a transient coordination primitive, not recovery state. On Windows
                # a locked byte cannot be read; Ledger recreates this file on the restored host.
                opsutil.archive(host_root, staging / "host.tar.gz", exclude=("ledger.lock",), exclude_root_only=True)
                for root in (config, host_root):
                    _reject_links(root)
                _reject_links(data, exclude=exclude, prefixes=DATA_EXCLUSION_PREFIXES)
                lock.check()
                _match_evidence(lock.snapshot, stop)
                _require_archived_projects(data, lock.snapshot["project_paths"])
                final_daemon = backup_host_guard.docker_host.Docker()
                opsutil.require(backup_db_guard.verify_local_daemon() == local_daemon,
                                "local Docker connection changed during backup")
                backup_host_guard.verify_stopped(install_dir, host_root, frozen_operation,
                                                 previous=stop, docker=final_daemon)
                opsutil.require(backup_db_guard.verify_db_binding(stop.container_id, pg_container, install_dir) == database,
                                "database container changed during backup")
                opsutil.require(format_compose.checkpoint(install_dir,database.container_id,pg_user,frozen_operation,
                    resolved_output,resolved_host,run=run) == format_reference,"format source checkpoint changed during backup")
                db_snapshot = lock.snapshot

            artifacts = [*REQUIRED_ARTIFACTS, "host.tar.gz"]
            manifest = {
                "format": FORMAT, "created_at": opsutil.utc_now(), "release_id": release_id,
                "schema_version": schema_version, "frozen_operation": frozen_operation,
                "installation": {name: properties[name] for name in IDENTITY_KEYS},
                "pg": {"container": pg_container, "user": pg_user, "database": pg_database},
                "offline_evidence": {"version": 1, "stop": dataclasses.asdict(stop),
                                     "database_container_id": database.container_id,
                                     "database_start_time": database.started_at,
                                     "database_binding": dataclasses.asdict(database),
                                     "local_daemon": dataclasses.asdict(local_daemon),
                                     "database": db_snapshot},
                "artifacts": [{"name": name, "bytes": (staging / name).stat().st_size,
                               "sha256": opsutil.sha256_file(staging / name)} for name in artifacts],
                "excluded": list(exclude), "excluded_paths": ["/".join(prefix) for prefix in DATA_EXCLUSION_PREFIXES],
                "host_bundle": True,
            }
            if format_reference is not None:
                manifest["format_ledger"] = format_reference
            if offline is not None:
                manifest[offline_roles.FIELD] = offline
            for name in artifacts:
                with (staging / name).open("r+b") as artifact:
                    os.fsync(artifact.fileno())
            opsutil.write_json(manifest_path(staging), manifest)
            # Verify the archives and signed evidence as a consumer would, before publishing.
            verify(staging)
            opsutil.fsync_directory(staging)
            bundle = output / ("backup-" + opsutil.utc_stamp() + "-" + _safe(release_id)
                               + "-" + opsutil.new_digest()[:16])
            opsutil.require(not bundle.exists(), "backup destination already exists")
            os.rename(staging, bundle)
            try:
                opsutil.fsync_directory(output)
            except OSError as failure:
                try:
                    os.rename(bundle, staging)
                    opsutil.fsync_directory(output)
                except OSError as rollback_failure:
                    raise opsutil.Rejected("backup publication uncertain; inspect the output directory") from rollback_failure
                raise opsutil.Rejected("backup publication failed; rollback was synced") from failure
            return bundle, manifest
    except backup_host_guard.protocol.Rejected as failure:
        raise opsutil.Rejected(str(failure)) from failure
    except OSError as failure:
        raise opsutil.Rejected("backup filesystem operation failed") from failure


def _reject_links(root, exclude=(), prefixes=()):
    opsutil.require(not root.is_symlink(), "backup source link is refused")
    for path in root.rglob("*"):
        relative = path.relative_to(root)
        if relative.parts[0] in exclude or opsutil.under_prefix(relative.parts, prefixes):
            continue
        opsutil.require(not path.is_symlink(), "backup source link is refused: " + path.name)
        metadata = path.stat()
        opsutil.require(stat.S_ISDIR(metadata.st_mode) or stat.S_ISREG(metadata.st_mode),
                        "backup source special file is refused: " + path.name)
        if stat.S_ISREG(metadata.st_mode):
            opsutil.require(metadata.st_nlink == 1, "backup source hard link is refused: " + path.name)


def _declared_exclusions(manifest):
    """The exclusion scope the bundle declares.

    Verification must judge a bundle by the scope it was written with, not by today's policy: a
    bundle produced before the CLI runtime staging directory was excluded holds that directory's
    files and is still a valid backup of what it recorded.
    """
    declared = manifest.get("excluded_paths", [])
    opsutil.require(isinstance(declared, list) and all(
        isinstance(item, str) and item and not item.startswith("/") and
        all(part not in ("", ".", "..") and "\\" not in part for part in item.split("/"))
        for item in declared), "backup exclusion list is invalid")
    return tuple(tuple(item.split("/")) for item in declared)


def _require_archived_projects(data, paths):
    backup_db_guard.require_project_paths(paths, DATA_EXCLUSION_PREFIXES)
    root = data.resolve()
    for path in paths:
        relative = path.removeprefix("/var/lib/agentsmaster/")
        candidate = data.joinpath(*relative.split("/"))
        opsutil.require(candidate.is_dir() and not candidate.is_symlink() and root in candidate.resolve().parents,
                        "registered project is missing from backup data")


def _match_evidence(snapshot, stop):
    deployment, hold = snapshot["deployment"], snapshot["maintenance"]
    opsutil.require(deployment["key_id"] == stop.key_id and deployment["host_ledger_id"] == stop.host_ledger_id
                    and deployment["app_incarnation"] == stop.old_app_incarnation
                    and deployment["deployment_epoch"] == stop.old_deployment_epoch
                    and hold["revision"] == stop.maintenance_revision
                    and hold["coverage"] == stop.coverage and hold["intent_set_hash"] == stop.intent_set_hash,
                    "database maintenance state does not match the stop certificate")


def verify(bundle):
    """Verify internal integrity; a bundled key cannot authenticate the bundle's origin."""
    try:
        return _verify(bundle)
    except (tarfile.TarError, OSError, ValueError, TypeError, KeyError) as failure:
        raise opsutil.Rejected("backup archive or manifest is invalid") from failure


def _verify(bundle):
    bundle = Path(bundle)
    opsutil.require(bundle.is_dir() and not bundle.is_symlink(), "backup directory is invalid")
    manifest = opsutil.read_json(manifest_path(bundle))
    opsutil.require(isinstance(manifest, dict), "backup manifest is invalid")
    opsutil.require(manifest.get("format") == FORMAT, "unsupported backup format")
    for name in ("release_id", "schema_version", "frozen_operation", "installation", "artifacts"):
        opsutil.require(name in manifest, "backup manifest is incomplete")
    opsutil.require(opsutil.is_hex64(manifest["frozen_operation"]), "backup has no valid maintenance operation id")
    opsutil.require(isinstance(manifest["artifacts"], list) and
                    all(isinstance(entry, dict) and isinstance(entry.get("name"), str)
                        for entry in manifest["artifacts"]), "backup artifact list is invalid")
    names = [entry["name"] for entry in manifest["artifacts"]]
    allowed = set(REQUIRED_ARTIFACTS) | {"host.tar.gz"}
    opsutil.require(len(names) == len(set(names)) and set(names) <= allowed,
                    "backup artifact list is invalid")
    for required in REQUIRED_ARTIFACTS:
        opsutil.require(required in names, "backup is missing " + required)
    opsutil.require(bool(manifest.get("host_bundle")) == ("host.tar.gz" in names),
                    "backup host artifact does not match manifest")
    for entry in manifest["artifacts"]:
        path = bundle / entry["name"]
        opsutil.require(path.is_file() and not path.is_symlink(), "backup artifact missing or linked: " + entry["name"])
        opsutil.require(path.stat().st_size == entry["bytes"], "backup artifact size changed: " + entry["name"])
        opsutil.require(opsutil.sha256_file(path) == entry["sha256"], "backup artifact digest changed: " + entry["name"])

    with __import__("tarfile").open(bundle / "config.tar.gz", "r:gz") as bundle_file:
        opsutil.validated_archive_members(bundle_file)
        member = _member(bundle_file, "install.properties")
        opsutil.require(member is not None, "backup has no install.properties")
        recorded = {}
        for line in bundle_file.extractfile(member).read().decode("utf-8").splitlines():
            if "=" in line and not line.strip().startswith("#"):
                name, value = line.split("=", 1)
                recorded[name.strip()] = value.strip()
    for name in IDENTITY_KEYS:
        opsutil.require(recorded.get(name) == manifest["installation"].get(name),
                        "backup configuration does not match its manifest: " + name)
    auth = None
    with __import__("tarfile").open(bundle / "config.tar.gz", "r:gz") as bundle_file:
        opsutil.validated_archive_members(bundle_file)
        member = _member(bundle_file, "auth.key")
        auth = member is not None and member.isfile() and member.size == 32 and len(bundle_file.extractfile(member).read()) == 32
    opsutil.require(auth, "backup has no usable authentication key")
    if "offline_evidence" in manifest:
        _verify_offline_evidence(bundle, manifest)
        manifest["evidence_assurance"] = "internally-consistent-not-origin-authenticated"
    else:
        manifest["evidence_assurance"] = "legacy-unverified"
    if "format_ledger" in manifest:
        reference=format_compose.verify_backup_reference(manifest["format_ledger"],manifest["frozen_operation"])
        source=manifest["offline_evidence"]["database"]["deployment"]
        opsutil.require(reference["deployment_epoch"]==source["deployment_epoch"],
                        "format ledger reference and guarded backup deployment differ")
    offline_roles.from_manifest(manifest)
    return manifest


def _verify_offline_evidence(bundle, manifest):
    evidence = manifest["offline_evidence"]
    opsutil.require(isinstance(evidence, dict) and evidence.get("version") == 1 and manifest.get("host_bundle"),
                    "offline backup evidence is incomplete")
    stop, snapshot = evidence.get("stop"), evidence.get("database")
    opsutil.require(isinstance(stop, dict) and isinstance(snapshot, dict) and
                    stop.get("operation_id") == manifest["frozen_operation"] and
                    opsutil.is_hex64(evidence.get("database_container_id")) and
                    isinstance(evidence.get("database_start_time"), str), "offline backup evidence is invalid")
    try:
        expected = backup_host_guard.StoppedEvidence(**stop)
        binding = backup_db_guard.DatabaseBinding(**evidence["database_binding"])
        local_daemon = backup_db_guard.LocalDaemonBinding(**evidence["local_daemon"])
        opsutil.require(binding.container_id == evidence["database_container_id"] and
                        binding.started_at == evidence["database_start_time"] and
                        binding.app_container_id == expected.container_id and
                        binding.engine_id == expected.engine_id == local_daemon.engine_id and
                        isinstance(binding.project, str) and binding.project,
                        "offline Docker evidence mismatch")
        installation = manifest["installation"]
        for local, field in (("installation.id", "installation_id"), ("deployment.id", "deployment_id"),
                             ("storage.id", "storage_id"), ("restore.epoch", "restore_epoch"),
                             ("install.operation", "install_operation")):
            opsutil.require(installation[local] == getattr(expected, field), "offline backup identity mismatch")
        deployment, hold = snapshot["deployment"], snapshot["maintenance"]
        opsutil.require(snapshot["database"] == manifest["pg"]["database"] and
                        snapshot["schema_version"] == manifest["schema_version"] and
                        snapshot["schema_failed_count"] == 0 and
                        deployment["trust_state"] == "PINNED" and deployment["registration_state"] == "COMMITTED" and
                        deployment["current_registration"] == expected.old_registration_digest and
                        deployment["maintenance_operation"] == expected.operation_id and
                        hold["operation_id"] == expected.operation_id and hold["state"] == "ACTIVE" and
                        hold["old_registration_digest"] == expected.old_registration_digest,
                        "offline database evidence mismatch")
        for local, column in (("installation.id", "installation_id"), ("deployment.id", "deployment_id"),
                              ("storage.id", "storage_id"), ("restore.epoch", "restore_epoch"),
                              ("install.operation", "install_operation_id")):
            opsutil.require(deployment[column] == installation[local], "offline database identity mismatch")
        _match_evidence(snapshot, expected)
        paths = snapshot["project_paths"]
        backup_db_guard.require_project_paths(paths, _declared_exclusions(manifest))
        directories = set()
        with tarfile.open(bundle / "data.tar.gz", "r:gz") as archive:
            for member in opsutil.validated_archive_members(archive):
                name = PurePosixPath(member.name)
                opsutil.require(not name.is_absolute() and ".." not in name.parts and
                                "\\" not in member.name and (member.isdir() or member.isfile()),
                                "backup data archive contains an unsafe member")
                if member.isdir():
                    directories.add(name.as_posix())
        opsutil.require(all(path.removeprefix("/var/lib/agentsmaster/") in directories for path in paths),
                        "backup data archive is missing a registered project")
        with tempfile.TemporaryDirectory(prefix="agentscommander-verify-") as temporary:
            root = Path(temporary)
            install, host = root / "install", root / "host"
            opsutil.extract(bundle / "config.tar.gz", install / "config")
            opsutil.extract(bundle / "host.tar.gz", host)
            backup_host_guard.verify_archived(install, host, manifest["frozen_operation"], stop)
    except (KeyError, TypeError, ValueError, OSError, tarfile.TarError) as failure:
        raise opsutil.Rejected("offline backup evidence is invalid") from failure


def _member(archive, name):
    """One named member, or None. `extractfile("name")` raises KeyError instead of answering None."""
    for member in archive.getmembers():
        if member.name == name:
            return member
    return None


def list_bundles(root):
    root = Path(root)
    opsutil.require(root.is_dir(), "backup root missing")
    found = []
    for candidate in sorted(root.iterdir()):
        if candidate.name.startswith("backup-") and candidate.is_dir() and manifest_path(candidate).is_file():
            manifest = opsutil.read_json(manifest_path(candidate))
            found.append({"bundle": candidate.name, "created_at": manifest.get("created_at"),
                          "release_id": manifest.get("release_id"),
                          "schema_version": manifest.get("schema_version")})
    return found


def _safe(value):
    cleaned = "".join(character for character in value if character.isalnum() or character in "-._")
    opsutil.require(cleaned, "release id is not usable in a file name")
    return cleaned[:64]


def _first_line(text):
    if isinstance(text, bytes):
        text = text.decode("utf-8", "replace")
    lines = (text or "").strip().splitlines()
    return lines[0][:200] if lines else "no detail"


def build_parser():
    parser = argparse.ArgumentParser(prog="backup.py", description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)

    make = sub.add_parser("create")
    make.add_argument("--install-dir", required=True)
    make.add_argument("--out", required=True)
    make.add_argument("--release-id", required=True)
    make.add_argument("--schema-version", type=int, required=True)
    make.add_argument("--frozen-operation", required=True)
    make.add_argument("--host-root")
    make.add_argument("--pg-container", default="db")
    make.add_argument("--pg-user", default="postgres")
    make.add_argument("--pg-database", default="agentsmaster")
    make.add_argument("--include-logs", action="store_true")
    make.add_argument("--pg-bootstrap")
    make.add_argument("--pg-installer")

    check = sub.add_parser("verify")
    check.add_argument("--backup", required=True)

    listing = sub.add_parser("list")
    listing.add_argument("--root", required=True)
    return parser


def main(argv):
    arguments = build_parser().parse_args(argv)
    try:
        if arguments.command == "create":
            bundle, manifest = create(arguments.install_dir, arguments.out, arguments.release_id,
                                      arguments.schema_version, arguments.frozen_operation,
                                      arguments.host_root, arguments.pg_container, arguments.pg_user,
                                      arguments.pg_database, include_logs=arguments.include_logs,
                                      pg_bootstrap=arguments.pg_bootstrap, pg_installer=arguments.pg_installer)
            opsutil.emit({"result": "OK", "command": "create", "bundle": str(bundle),
                          "artifacts": [entry["name"] for entry in manifest["artifacts"]],
                          "schema_version": manifest["schema_version"],
                          "frozen_operation": manifest["frozen_operation"]})
        elif arguments.command == "verify":
            manifest = verify(arguments.backup)
            opsutil.emit({"result": "OK", "command": "verify", "release_id": manifest["release_id"],
                          "schema_version": manifest["schema_version"],
                          "evidence_assurance": manifest["evidence_assurance"],
                          "artifacts": [entry["name"] for entry in manifest["artifacts"]]})
        else:
            opsutil.emit({"result": "OK", "command": "list", "bundles": list_bundles(arguments.root)})
    except opsutil.Rejected as refusal:
        return opsutil.refuse(refusal)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
