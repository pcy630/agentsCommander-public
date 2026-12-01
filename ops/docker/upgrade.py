"""Offline upgrade against an operator-verified release manifest and backup.

The manifest hash and the backup must come from trusted sources chosen by the operator; a hash
does not authenticate a publisher. Other database clients and host/container writers must be
excluded from the backup until migration completes. The maintenance snapshot cannot establish
that arbitrary database contents still match the dump. Cross-schema upgrades remain unverified.
"""
from __future__ import annotations

import argparse
import contextlib
import dataclasses
import hmac
import json
import re
import shutil
import sys
import tempfile
from pathlib import Path

import backup as backup_module
import backup_db_guard
import backup_host_guard
import opsutil


def _release(path, expected):
    opsutil.require(opsutil.is_hex64(expected), "a trusted release manifest SHA-256 is required")
    path = Path(path)
    opsutil.require(path.is_file() and not path.is_symlink(), "release manifest is missing or a symlink")
    raw = path.read_bytes()
    opsutil.require(len(raw) <= 65536 and hmac.compare_digest(opsutil.sha256_bytes(raw), expected),
                    "release manifest hash mismatch")

    def unique(pairs):
        result = {}
        for key, value in pairs:
            opsutil.require(key not in result, "duplicate release manifest key")
            result[key] = value
        return result

    try:
        manifest = json.loads(raw, object_pairs_hook=unique)
    except (ValueError, UnicodeError) as failure:
        raise opsutil.Rejected("invalid release manifest") from failure
    opsutil.require(isinstance(manifest, dict) and type(manifest.get("manifestVersion")) is int and
                    manifest["manifestVersion"] == 1, "unsupported release manifest")
    opsutil.require(isinstance(manifest.get("releaseId"), str) and
                    re.fullmatch(r"[A-Za-z0-9._-]{1,128}", manifest["releaseId"]) is not None,
                    "invalid release identity")
    opsutil.require(isinstance(manifest.get("sourceCommit"), str) and
                    re.fullmatch(r"(?:[0-9a-f]{40}|[0-9a-f]{64})", manifest["sourceCommit"]) is not None,
                    "invalid release source commit")
    opsutil.require(type(manifest.get("expectedSchemaVersion")) is int and
                    0 < manifest["expectedSchemaVersion"] <= 9999 and
                    type(manifest.get("helperApiVersion")) is int and manifest["helperApiVersion"] == 2,
                    "invalid release schema or helper version")
    for name in ("appImageId", "gatewayImageId"):
        image = manifest.get(name)
        opsutil.require(isinstance(image, str) and image.startswith("sha256:") and
                        opsutil.is_hex64(image[7:]), "invalid target image identity")
    return manifest


def _images(manifest, run):
    for name in ("appImageId", "gatewayImageId"):
        image = manifest[name]
        code, out, _ = run(["docker", "image", "inspect", image, "--format", "{{.Id}}"], timeout=30)
        opsutil.require(code == 0 and out.decode("utf-8", "strict").strip() == image,
                        "target image is unavailable or does not match")


def _detail(stderr):
    """One bounded stderr line, so a refusal names its cause instead of only its symptom."""
    lines = [line.strip() for line in (stderr or b"").decode("utf-8", "replace").splitlines() if line.strip()]
    return "" if not lines else " (" + lines[-1][:200] + ")"


def _migration_leftover(cidfile, run):
    """A killed client can leave the migration container running; report its state, never guess."""
    try:
        identifier = Path(cidfile).read_text(encoding="ascii").strip()
    except OSError:
        return ""
    if re.fullmatch(r"[0-9a-f]{64}", identifier) is None:
        return ""
    code, out, _ = run(["docker", "inspect", "--type", "container", "--format",
                        "{{.State.Status}}", identifier], timeout=30)
    state = out.decode("utf-8", "replace").strip() if code == 0 else "uninspectable"
    return ("; migration container " + identifier[:12] + " is " + state
            + " - wait for it to finish or stop it before starting the application")


def _only_database(database, run):
    code, out, _ = run(["docker", "ps", "--no-trunc", "--filter",
                        "label=com.docker.compose.project=" + database.project,
                        "--format", "{{.ID}}"], timeout=30)
    running = out.decode("ascii", "strict").splitlines() if code == 0 else None
    opsutil.require(running == [database.container_id],
                    "another project container is running or the database is unavailable"
                    + ("" if running is None else " (running: " + ", ".join(running[:3]) + ")"))


@contextlib.contextmanager
def _checked(install_dir, host_root, bundle, release_manifest, manifest_sha256, run):
    opsutil.require(host_root is not None and bundle is not None and release_manifest is not None,
                    "host ledger, backup and trusted release manifest are required")
    install, host = Path(install_dir), Path(host_root)
    opsutil.require(install.is_absolute() and install.is_dir() and not install.is_symlink() and
                    host.is_absolute() and host.is_dir() and not host.is_symlink(),
                    "installation and host ledger directories must exist")
    release = _release(release_manifest, manifest_sha256)
    verified = backup_module.verify(bundle)
    opsutil.require(verified.get("evidence_assurance") == "internally-consistent-not-origin-authenticated" and
                    isinstance(verified.get("offline_evidence"), dict), "verified offline backup required")
    current, target = verified["schema_version"], release["expectedSchemaVersion"]
    opsutil.require(type(current) is int and 0 < current <= target,
                    "forward-only: downgrade requires restore.py")
    properties = opsutil.read_properties(install / "config" / "install.properties")
    opsutil.require(all(properties.get(k) == verified["installation"].get(k)
                        for k in backup_module.IDENTITY_KEYS), "backup installation identity mismatch")
    db_config = opsutil.read_properties(install / "config" / "db.properties")
    pg = verified["pg"]
    opsutil.require(db_config.get("url") == "jdbc:postgresql://db:5432/" + pg["database"] and
                    db_config.get("username") == pg["user"] and db_config.get("schema"),
                    "backup database settings do not match installation")
    evidence = verified["offline_evidence"]
    operation = verified["frozen_operation"]
    try:
        with backup_host_guard.ledger.Ledger(host).locked():
            local = backup_db_guard.verify_local_daemon()
            stop = backup_host_guard.verify_stopped(install, host, operation)
            database = backup_db_guard.verify_db_binding(stop.container_id, pg["container"], install)
            opsutil.require(dataclasses.asdict(stop) == evidence["stop"] and
                            dataclasses.asdict(database) == evidence["database_binding"] and
                            dataclasses.asdict(local) == evidence["local_daemon"] and
                            local.engine_id == stop.engine_id == database.engine_id,
                            "live stop or Docker identity differs from backup")
            _images(release, run)

            def guard(version):
                return backup_db_guard.BackupDbGuard(database.container_id, pg["user"], pg["database"],
                    db_config["schema"], properties, operation, stop.old_registration_digest,
                    expected_schema_version=version)

            with guard(current) as lock:
                backup_module._match_evidence(lock.snapshot, stop)
                opsutil.require(lock.snapshot == evidence["database"],
                                "live database maintenance snapshot differs from backup")
                lock.check()
            # Flyway cannot migrate while the guard holds its SHARE lock on flyway history. The
            # operator must exclude external writers across this release-and-migrate interval.
            opsutil.require(backup_db_guard.verify_local_daemon() == local,
                            "Docker connection changed during preflight")
            backup_host_guard.verify_stopped(install, host, operation, previous=stop)
            opsutil.require(backup_db_guard.verify_db_binding(stop.container_id, pg["container"], install) == database,
                            "database container changed during preflight")
            _only_database(database, run)
            yield release, current, target, local, stop, database, guard, pg["container"]
    except backup_host_guard.protocol.Rejected as failure:
        raise opsutil.Rejected("host evidence rejected") from failure
    except (OSError, ValueError, TypeError, KeyError, UnicodeError) as failure:
        raise opsutil.Rejected("upgrade verification failed") from failure


def preflight(install_dir, release_manifest, bundle, run=opsutil.run, *, host_root=None, manifest_sha256=None):
    with _checked(install_dir, host_root, bundle, release_manifest, manifest_sha256, run) as checked:
        release, current, target, *_ = checked
        return {"current_schema": current, "target_schema": target, "release_id": release["releaseId"],
                "source_commit": release["sourceCommit"], "migration_required": current != target,
                "app_image_id": release["appImageId"], "gateway_image_id": release["gatewayImageId"]}


def apply(install_dir, compose_file=None, expected_from=None, expected_to=None, run=opsutil.run,
          project=None, *, host_root=None, backup=None, release_manifest=None, manifest_sha256=None):
    opsutil.require(compose_file is None and expected_from is None and expected_to is None and project is None,
                    "manual migration arguments are not accepted")
    with _checked(install_dir, host_root, backup, release_manifest, manifest_sha256, run) as checked:
        release, current, target, local, stop, database, guard, db_name = checked
        config = database.config_source
        opsutil.require("," not in config and "\n" not in config and "\r" not in config,
                        "unsupported installation path")
        workspace = Path(tempfile.mkdtemp(prefix="agentsmaster-upgrade-"))
        cidfile = workspace / "migration.cid"
        argv = ["docker", "run", "--rm", "--pull", "never", "--network", database.network_id,
                "--label", "com.docker.compose.project=" + database.project,
                "--cidfile", str(cidfile),
                "--mount", "type=bind,source=" + config + ",target=/etc/agentsmaster,readonly",
                "--entrypoint", "python3", release["appImageId"], "/opt/agentsmaster/bin/migrate.py",
                "--expected-from", str(current), "--expected-to", str(target)]
        # Re-read the binding immediately before the one command that writes to the database: the
        # earlier checks in this window do not cover a container replaced while preflight ran.
        opsutil.require(backup_db_guard.verify_db_binding(stop.container_id, db_name, install_dir) == database,
                        "database container changed before migration")
        try:
            code, out, err = run(argv)
        except opsutil.Rejected as unavailable:
            raise opsutil.Rejected(str(unavailable) + _migration_leftover(cidfile, run)) from unavailable
        opsutil.require(code == 0 and (b"MIGRATION_MIGRATE_OK" in out or b"MIGRATION_VALIDATE_OK" in out),
                        "migration failed or returned no success marker; keep application stopped"
                        + _detail(err) + _migration_leftover(cidfile, run))
        opsutil.require(backup_db_guard.verify_local_daemon() == local,
                        "Docker connection changed during migration")
        backup_host_guard.verify_stopped(install_dir, host_root, stop.operation_id, previous=stop)
        opsutil.require(backup_db_guard.verify_db_binding(stop.container_id, db_name, install_dir) == database,
                        "database container changed during migration")
        _only_database(database, run)
        with guard(target) as lock:
            backup_module._match_evidence(lock.snapshot, stop)
            lock.check()
        shutil.rmtree(workspace, ignore_errors=True)
        return {"result": "OK", "command": "apply", "from": current, "to": target,
                "app_image_id": release["appImageId"], "gateway_image_id": release["gatewayImageId"]}


def build_parser():
    parser = argparse.ArgumentParser(prog="upgrade.py", description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)
    for command in ("preflight", "apply"):
        item = sub.add_parser(command)
        for option in ("install-dir", "host-root", "backup", "release-manifest", "manifest-sha256"):
            item.add_argument("--" + option, required=True)
    return parser


def main(argv):
    args = build_parser().parse_args(argv)
    try:
        if args.command == "preflight":
            result = preflight(args.install_dir, args.release_manifest, args.backup,
                               host_root=args.host_root, manifest_sha256=args.manifest_sha256)
            opsutil.emit(dict(result, result="OK", command="preflight"))
        else:
            opsutil.emit(apply(args.install_dir, host_root=args.host_root, backup=args.backup,
                               release_manifest=args.release_manifest, manifest_sha256=args.manifest_sha256))
    except opsutil.Rejected as refusal:
        return opsutil.refuse(refusal)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
