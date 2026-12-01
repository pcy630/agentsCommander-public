"""Offline restore of one installation into a fresh directory.

A restore is not "copy the files back". Three things must be true or the result is a second,
half-alive environment:

1. the old environment is proven stopped — every container of the old compose project is gone,
   not just "probably down";
2. the restored installation gets a new install operation, a new startup challenge and a bumped
   deployment epoch, recorded in both the private configuration and the deployment row, so no
   startup challenge, local binding or receipt from before the restore can match again;
3. the deployment generation is never rolled back. The consumption history is immutable, so the
   only way forward is the maintenance hold that came back inside the bundle: recover with the stop
   certificate the host signed before the old environment was destroyed, complete a RECOVERY
   registration, and only then resume the queue — explicitly.

`restore.epoch` is deliberately *not* rotated. The gate requires
`maintenance.restore_epoch == proof.restore_epoch == certificate.restore_epoch ==
installation.restore_epoch` for the recovery of a restored hold (JdbcContainerExecutionGate.consume
and .registration): the registration, the hold and the death certificate were all signed against the
epoch that was in force when the bundle was taken. Rotating it would make those four values
impossible to reconcile, and the restored installation could never be re-registered — permanently
closed. Freshness after a restore is carried by `deployment_epoch`, a new `startup_challenge` and a
new `install.operation`; the frozen history itself is what proves the old environment is gone.

`prepare` does everything that needs no database and writes `restore-plan.json`.
`finalize` restores the dump into a running database and applies the new operation and challenge.
"""

from __future__ import annotations

import argparse
import dataclasses
import json
import os
import sys
from pathlib import Path

import backup as backup_module
import backup_db_guard
import format_compose
import opsutil
import offline_roles
import role_policy
import restore_db_guard
from install.layout import release_schema_version

INSTALL_DIR = Path(__file__).resolve().with_name("install")
if str(INSTALL_DIR) not in sys.path:
    sys.path.insert(0, str(INSTALL_DIR))

# The installer owns the key set; the restore re-reads it from there instead of restating it.
import install_init  # noqa: E402
from install_init import IDENTITY_KEYS, INSTALL_KEYS  # noqa: E402
import layout  # noqa: E402

CONFIG_DIRECTORIES = ("config", "data")


def restore_host(bundle, target, *, install_dir):
    """Restore host ledger and keys to a new, private directory without overwriting."""
    manifest = backup_module.verify(bundle)
    artifacts = [item.get("name") for item in manifest["artifacts"]]
    opsutil.require(manifest.get("host_bundle") and artifacts.count("host.tar.gz") == 1,
                    "backup has no verified host archive")
    target = Path(target)
    opsutil.require(not target.exists() and not target.is_symlink(), "host target already exists")
    source, destination = Path(bundle).resolve(), target.resolve()
    opsutil.require(not (source == destination or source in destination.parents or destination in source.parents),
                    "host target must be outside the backup")
    install = Path(install_dir)
    opsutil.require(install.is_dir() and not install.is_symlink(), "restored installation directory is required")
    install = install.resolve()
    reference = manifest.get("format_ledger")
    if reference is not None:
        opsutil.require(format_compose.observe(reference["ledger"]["root"],install,source,destination)==reference["ledger"],
                        "external format ledger changed")
    opsutil.require(not (install == destination or install in destination.parents or destination in install.parents),
                    "host target must be outside the restored installation")
    try:
        target.mkdir(mode=0o700, parents=False, exist_ok=False)
    except FileExistsError as failure:
        raise opsutil.Rejected("host target already exists") from failure
    if os.name == "posix":
        os.chmod(target, 0o700)
    marker = target / ".restore-incomplete"
    marker.write_text("Do not use this host directory until restore-host succeeds.\n", encoding="ascii")
    opsutil.extract(Path(bundle) / "host.tar.gz", target)
    marker.unlink()
    return target


def prepare(bundle, target, old_project=None, run=opsutil.run, *, format_ledger_root=None):
    manifest = backup_module.verify(bundle)
    bundle, target = Path(bundle), Path(target)
    external=format_compose.prepared_ledger(manifest.get("format_ledger"),format_ledger_root,target,bundle)

    installed = target / "config" / "install.properties"
    opsutil.require(not installed.exists(), "target already holds an installation; a restore never overwrites one")
    opsutil.require(not (target / "restore-plan.json").exists(), "target already holds a restore plan")
    opsutil.require(isinstance(old_project, str) and
                    __import__("re").fullmatch(r"[a-z0-9][a-z0-9_-]{0,62}", old_project) is not None,
                    "the original Compose project is required")
    if "offline_evidence" in manifest:
        opsutil.require(manifest["offline_evidence"]["database_binding"]["project"] == old_project,
                        "Compose project does not match the guarded backup")
    opsutil.require(not target.is_symlink() and (not target.exists() or
                    (target.is_dir() and not any(target.iterdir()))), "restore target must be empty")
    daemon = backup_db_guard.verify_local_daemon()
    require_project_stopped(old_project, run)
    opsutil.require(backup_db_guard.verify_local_daemon() == daemon, "Docker connection changed during prepare")

    target.mkdir(parents=True, exist_ok=True)
    # Both archives were taken from `<install>/config` and `<install>/data`, so their members are
    # relative to those two directories and each is extracted back into its own place.
    opsutil.extract(bundle / "config.tar.gz", target / "config",
                    allowed_prefixes=("install.properties", "install.marker", "db.properties",
                                      "auth.key", "trust-public.pem", "web.properties", "evidence",format_compose.MOUNT_PIN))
    opsutil.extract(bundle / "data.tar.gz", target / "data", allowed_prefixes=_data_prefixes(bundle))
    if manifest.get("host_bundle"):
        opsutil.require(manifest.get("host_bundle") and (bundle / "host.tar.gz").is_file(),
                        "backup claims a host bundle that is not present")

    config = target / "config"
    pin=config/format_compose.MOUNT_PIN
    opsutil.require((external is None)==(not pin.exists()),"backup format mount pin and reference differ")
    if external is not None:
        opsutil.require(opsutil.read_properties(pin)==format_compose.mount_pin(external),"backup format mount pin differs")
    properties = opsutil.read_properties(config / "install.properties")
    opsutil.require(set(properties) == set(INSTALL_KEYS), "install.properties key set changed")
    for name in IDENTITY_KEYS:
        opsutil.require(properties[name] == manifest["installation"][name],
                        "restored configuration does not match the backup: " + name)

    # The epoch stays: the gate reconciles it across the restored hold, its death certificate and
    # the installation, and all three were signed against the epoch the bundle carries. Everything
    # that makes this a *new* incarnation is rotated below instead.
    restore_epoch = properties["restore.epoch"]
    install_operation = opsutil.new_digest()
    properties["install.operation"] = install_operation
    opsutil.write_properties(config / "install.properties", properties, list(properties))

    marker = opsutil.read_properties(config / "install.marker")
    for name in IDENTITY_KEYS:
        marker[name] = properties[name]
    opsutil.write_properties(config / "install.marker", marker, list(marker))
    repair_restored_tree(target)

    startup_challenge = opsutil.new_digest()
    plan = {
        "format": 1,
        "created_at": opsutil.utc_now(),
        "backup": str(bundle),
        "target": str(target),
        "old_project": old_project,
        "local_daemon": dataclasses.asdict(daemon),
        "release_id": manifest["release_id"],
        "schema_version": manifest["schema_version"],
        "previous": {name: manifest["installation"][name] for name in IDENTITY_KEYS},
        "restore_epoch": restore_epoch,
        "install_operation": install_operation,
        "startup_challenge": startup_challenge,
        "frozen_operation": manifest["frozen_operation"],
        "pg": manifest["pg"],
        "steps": [
            "start db, then run: restore.py finalize --target " + str(target),
            "start the application: docker compose up -d",
            ("restore the backed-up host ledger and signing key into a new private directory: "
             "restore.py restore-host --backup " + str(bundle) + " --target <new host directory> --install-dir "
             + str(target) + "; "
             "confirm the restored evidence contains the signed stop certificate"
             if manifest.get("offline_evidence") else
             "legacy bundle: the operation ID alone does not prove a stopped environment; "
             "obtain the matching stop certificate and current host ledger independently"),
            "complete the maintenance hold the bundle carries: host_maintenance.py recover "
            "--operation " + manifest["frozen_operation"] + " --container <restored container> --evidence "
            + str(Path(target) / "config" / "evidence"),
            "complete the RECOVERY registration: host_maintenance.py register --container <restored "
            "container> --evidence " + str(Path(target) / "config" / "evidence") + " --operation "
            + manifest["frozen_operation"] + " --proof <proof_digest> --generation <generation>",
            "the queue is still paused: resume it explicitly with POST /api/queue/resume",
        ],
    }
    offline=offline_roles.from_manifest(manifest)
    if offline is not None:
        plan[offline_roles.FIELD]=offline
        plan["backup_manifest_sha256"]=opsutil.sha256_file(bundle/"manifest.json")
    if external is not None:
        plan["format_ledger"]=external
        plan["format_source"]=manifest["format_ledger"]
    opsutil.write_json(target / "restore-plan.json", plan)
    return plan


def require_project_stopped(project, run):
    code, out, error = run(["docker", "ps", "--filter",
                            "label=com.docker.compose.project=" + project, "--format", "{{.Names}}"])
    opsutil.require(code == 0, "cannot enumerate containers: " + _first_line(error))
    running = [line for line in out.decode("utf-8", "replace").splitlines() if line.strip()]
    opsutil.require(not running, "the old environment is still running: " + ",".join(running))


def finalize(target, plan_path=None, run=opsutil.run):
    registered=format_compose.read_registration(target)
    format_compose.require_mount_pin(target,registered)
    with format_compose.locked(registered):
        return _finalize(target,plan_path,run)


def _finalize(target, plan_path, run):
    target = Path(target)
    plan = opsutil.read_json(plan_path or (target / "restore-plan.json"))
    opsutil.require(plan.get("format") == 1, "unsupported restore plan")
    opsutil.require(Path(plan.get("target", "")).resolve() == target.resolve(), "restore target changed")
    opsutil.require(opsutil.is_hex64(plan["restore_epoch"]), "restore plan has no restore epoch")
    opsutil.require(opsutil.is_hex64(plan.get("install_operation")) and
                    opsutil.is_hex64(plan.get("startup_challenge")), "restore plan identity is invalid")
    opsutil.require(isinstance(plan.get("old_project"), str) and plan["old_project"],
                    "restore plan has no original Compose project; prepare a new target")
    bundle = Path(plan["backup"])
    manifest = backup_module.verify(bundle)
    opsutil.require(manifest["schema_version"] == plan["schema_version"], "the backup changed after prepare")

    properties = opsutil.read_properties(target / "config" / "install.properties")
    opsutil.require(properties["restore.epoch"] == plan["restore_epoch"],
                    "the restored configuration is not the prepared one")
    opsutil.require(properties["install.operation"] == plan["install_operation"],
                    "the restored configuration is not the prepared one")

    pg = manifest["pg"]
    database = restore_db_guard.verify_restore_database(target, pg["container"], project=plan["old_project"])
    try:
        prepared_daemon = backup_db_guard.LocalDaemonBinding(**plan["local_daemon"])
    except (KeyError, TypeError) as failure:
        raise opsutil.Rejected("restore plan has no verified local Docker identity") from failure
    opsutil.require(database.daemon == prepared_daemon, "restore Docker connection differs from prepare")
    offline=offline_roles.from_manifest(manifest)
    if offline is not None:
        return finalize_with_offline_roles(target,plan,bundle,manifest,database,offline,properties,run)
    opsutil.require(offline_roles.FIELD not in plan,"restore offline policy changed")
    restore_db_guard.verify_database_empty(database.container_id, pg["user"], pg["database"], run=run)
    opsutil.require(restore_db_guard.verify_restore_database(target, pg["container"], project=plan["old_project"]) == database,
                    "restore database changed before pg_restore")
    format_compose.require_restore_fence(target,plan,manifest,database.container_id,run=run)
    dump = (bundle / "db.dump").read_bytes()
    try:
        with (target / ".restore-finalize-started").open("x", encoding="ascii") as marker:
            marker.write("A restore was started; do not repeat it against this database.\n")
            marker.flush()
            os.fsync(marker.fileno())
        opsutil.fsync_directory(target)
    except FileExistsError as failure:
        raise opsutil.Rejected("restore already started; prepare a new empty target") from failure
    except OSError as failure:
        raise opsutil.Rejected("cannot persist restore start marker; prepare a new empty target") from failure
    code, _, error = run(["docker", "exec", "-i", database.container_id, "pg_restore", "-U", pg["user"],
                          "--exit-on-error", "--no-owner", "-d", pg["database"]], input_bytes=dump)
    opsutil.require(code == 0, "pg_restore failed: " + _first_line(error))
    opsutil.require(restore_db_guard.verify_restore_database(target, pg["container"], project=plan["old_project"]) == database,
                    "restore database changed during pg_restore")
    deployment_epoch, generation, trust_state = finalize_database_deployment(
        database.container_id, pg["user"], pg["database"], schema_of(target), plan, run=run)
    opsutil.require(restore_db_guard.verify_restore_database(target, pg["container"], project=plan["old_project"]) == database,
                    "restore database changed during finalization")
    format_compose.require_restore_fence(target,plan,manifest,database.container_id,run=run)
    if "format_ledger" in manifest:
        source=manifest["format_ledger"]
        opsutil.require(deployment_epoch==source["deployment_epoch"]+1 and generation==source["generation"],
                        "format restore returned a different container generation")
    return {"result": "OK", "command": "finalize", "installation_id": properties["installation.id"],
            "restore_epoch": plan["restore_epoch"], "deployment_epoch": deployment_epoch,
            "generation": generation, "trust_state": trust_state, "next": plan["steps"][2:]}


def finalize_with_offline_roles(target,plan,bundle,manifest,database,offline,properties,run):
    pg=manifest["pg"]
    schema=schema_of(target)
    registered=format_compose.read_registration(target)
    opsutil.require(registered is not None and registered["database"]==pg["database"] and registered["runtime"]==pg["user"]
                    and registered["schema"]==schema and plan.get(offline_roles.FIELD)==offline
                    and opsutil.sha256_file(bundle/"manifest.json")==plan["backup_manifest_sha256"],"restore offline inputs changed")
    marker=target/".restore-finalize-started"
    binding={"format":1,"target_system_id":registered["system_id"],"install_operation":plan["install_operation"],
             "archive_manifest_sha256":plan["backup_manifest_sha256"],offline_roles.FIELD:offline}
    check_db=lambda: opsutil.require(restore_db_guard.verify_restore_database(target,pg["container"],project=plan["old_project"],run=run)==database,
                                     "restore database changed during finalization")
    actual=database.container_id
    if marker.exists() or marker.is_symlink():
        opsutil.require(opsutil.read_json(marker)==binding,"restore start marker binding changed")
        format_compose.check_db(registered,actual,registered["maintenance"],run=run)
        offline_roles.validate_database(actual,pg["database"],schema,registered,offline,reentry=True,run=run)
        offline_roles.reseal_if_open(actual,pg["database"],offline,run=run)
        raise opsutil.Rejected("restore already started; inspect this target without replaying it")
    restore_db_guard.verify_database_empty(actual,registered["maintenance"],pg["database"],run=run)
    check_db()
    target_mark=format_compose.require_restore_fence(target,plan,manifest,actual,run=run)["mark"]
    offline_roles.validate_database(actual,pg["database"],schema,registered,offline,empty=True,run=run)
    dump=(bundle/"db.dump").read_bytes()
    import hashlib
    [artifact]=[a for a in manifest["artifacts"] if a["name"]=="db.dump"]
    opsutil.require(hashlib.sha256(dump).hexdigest()==artifact["sha256"],"database archive changed after verification")
    try:
        with marker.open("x",encoding="ascii") as file:
            json.dump(binding,file,sort_keys=True)
            file.write("\n")
            file.flush()
            os.fsync(file.fileno())
        opsutil.fsync_directory(target)
    except FileExistsError as failure:
        raise opsutil.Rejected("restore already started; inspect this target without replaying it") from failure
    except OSError as failure:
        raise opsutil.Rejected("cannot persist restore start marker") from failure
    with offline_roles.target_ddl(actual,pg["database"],offline,run=run) as installer:
        code,_,error=run(["docker","exec","-i",actual,"pg_restore","-U",installer,"--exit-on-error","--single-transaction",
                          "--no-owner","--no-privileges","-d",pg["database"]],input_bytes=dump)
        opsutil.require(code==0,"pg_restore failed: "+_first_line(error))
        check_db()
        verify_restored_mark(actual,installer,pg["database"],schema,target_mark,run=run)
        deployment_epoch,generation,trust_state=finalize_database_deployment(actual,installer,pg["database"],schema,plan,run=run)
    check_db()
    format_compose.require_restore_fence(target,plan,manifest,actual,run=run)
    source=manifest["format_ledger"]
    opsutil.require(deployment_epoch==source["deployment_epoch"]+1 and generation==source["generation"],
                    "format restore returned a different container generation")
    sql=role_policy.seal(pg["database"],schema,offline["bootstrap"],registered["runtime"],registered["legacy"],
                         registered["maintenance"],offline["installer"],restored=target_mark)
    format_compose.psql(actual,offline["bootstrap"],pg["database"],sql,run=run)
    return {"result":"OK","command":"finalize","installation_id":properties["installation.id"],"restore_epoch":plan["restore_epoch"],
            "deployment_epoch":deployment_epoch,"generation":generation,"trust_state":trust_state,"offline_policy_sealed":True,
            "next":plan["steps"][2:]}


def verify_restored_mark(container,installer,database,schema,mark,*,run):
    from uuid import UUID

    receipt,host=str(UUID(mark["receipt"])),str(UUID(mark["host"]))
    epoch,state=mark["epoch"],mark["state"]
    opsutil.require(type(epoch) is int and epoch>=2 and mark["bytes"] is True and mark["readerFloor"]=="bytes-v1"
                    and state in ("DUAL_READ_LEGACY_WRITE","BYTES_WRITER_ENABLED"),"signed restored gate is invalid")
    gate=qualified(schema,"wf_projection_format_gate")
    history=qualified(schema,"flyway_schema_history")
    matched=format_compose.psql(container,installer,database,
        f"select current_user='{installer}' and exists(select 1 from {gate} where singleton and writer_epoch={epoch} "
        f"and host_id='{host}' and receipt_id='{receipt}' and state='{state}' and bytes_may_exist and reader_floor='bytes-v1') "
        f"and (select max(version::integer) from {history} where success)={release_schema_version()} and not exists(select 1 from {history} where not success);",run=run)
    opsutil.require(matched=="t","restored archive differs from the signed format gate")


def finalize_database_deployment(container_id, user, database, schema, plan, *, run=opsutil.run):
    """Apply the existing deployment marker after a successful, separately verified database restore."""
    for field in ("install_operation", "startup_challenge", "restore_epoch"):
        opsutil.require(opsutil.is_hex64(plan.get(field)), "restore database deployment marker is invalid")
    # The gate lives in the installation's configured schema, and a bare `psql` searches
    # `"$user", public`. Qualifying the table is what makes this statement run against `am`, the
    # schema the product's own installer writes.
    #
    # `restore_epoch` is asserted, not written: the row, the private configuration and every signed
    # registration must keep agreeing on it, or the recovery the plan prescribes can never complete.
    statement = (
        "update " + qualified(schema, "container_deployment") + " set install_operation_id='"
        + plan["install_operation"] + "',"
        " deployment_epoch=deployment_epoch+1,"
        " startup_challenge='" + plan["startup_challenge"] + "',"
        " current_registration=null, registration_state='UNREGISTERED',"
        " revision=revision+1 where id=1 and restore_epoch='" + plan["restore_epoch"] + "'"
        " returning deployment_epoch, generation, trust_state"
    )
    # `-q` keeps psql's `UPDATE 1` command tag out of the tuple stream: without it the last field of
    # the row would read `PINNED\nUPDATE 1`.
    code, out, error = run(["docker", "exec", container_id, "psql", "-q", "-U", user,
                            "-d", database, "-tAc", statement])
    opsutil.require(code == 0, "deployment row update failed: " + _first_line(error))
    first = out.decode("utf-8", "replace").strip().splitlines()
    fields = (first[0] if first else "").split("|")
    opsutil.require(len(fields) == 3, "deployment row not updated; the restore is incomplete")
    epoch, generation, trust = fields
    return int(epoch), int(generation), trust


PRIVATE_FILES = ("install.properties", "install.marker", "db.properties", "auth.key")


def repair_restored_tree(target):
    """Re-apply the installation's ownership and permissions, or refuse where that is impossible.

    Two facts are lost by a bundle and both are contract, not preference:

    * `opsutil.archive` zeroes uid/gid, and `opsutil.extract` uses the `data` filter, which ignores
      directory modes outright — every restored directory is 0755 owned by whoever ran the restore;
    * as a result the application either cannot read `config/`/`auth.key` (Spring refuses with `Auth
      key directory must be 0700 and key permissions private`) or cannot write its live identity
      (`entrypoint refused: unable to reset the live identity (Permission denied)`), and `data/live`
      at 0755 also fails the application's own `LIVE_IDENTITY_DIRECTORY_INVALID` check.

    The repair is the installer's own: `install_init.private_directory`/`harden` are the functions a
    fresh install runs, so a restored directory and a created one end up identical. `logs/` is
    excluded from the bundle on purpose and is therefore re-created here, exactly as install-init
    creates it.
    """
    if os.name != "posix" or not hasattr(os, "geteuid"):
        return
    if os.geteuid() != 0:
        opsutil.require(os.geteuid() == layout.APP_UID,
                        "restore must run as root (or as uid " + str(layout.APP_UID) + "): the restored "
                        "configuration and data would otherwise belong to a uid the application cannot use")
    root = Path(target)
    if os.geteuid() == 0:
        # Everything inside the two trees belongs to the runtime uid on a live installation,
        # including project files and attachments that no mode rule names individually.
        for name in CONFIG_DIRECTORIES:
            base = root / name
            if not base.is_dir():
                continue
            for path in [base, *sorted(base.rglob("*"))]:
                try:
                    os.chown(path, layout.APP_UID, layout.APP_GID, follow_symlinks=False)
                    owner = path.lstat()
                    opsutil.require(owner.st_uid == layout.APP_UID and owner.st_gid == layout.APP_GID,
                                    "restored ownership mismatch: " + path.name)
                except OSError as failure:
                    raise opsutil.Rejected("cannot restore ownership: " + path.name) from failure
    directories = [root / "config", root / "data", root / "config" / "evidence"]
    directories += [root / "data" / Path(name).name for name in layout.DATA_DIRS]
    try:
        for directory in directories:
            install_init.private_directory(directory)
        for name in PRIVATE_FILES:
            path = root / "config" / name
            if path.is_file():
                install_init.harden(path)
    except install_init.Refused as refusal:
        raise opsutil.Rejected(str(refusal)) from refusal


def schema_of(target):
    """The database schema this installation owns, read from the restored descriptor."""
    descriptor = Path(target) / "config" / "db.properties"
    if not descriptor.is_file():
        return "public"
    schema = (opsutil.read_properties(descriptor).get("schema") or "public").strip()
    return schema


def qualified(schema, table):
    """`schema.table` with both parts validated: a descriptor is configuration, not SQL."""
    opsutil.require(__import__("re").fullmatch(r"[a-z_][a-z0-9_]{0,62}", schema or "") is not None,
                    "database schema name is not usable: " + str(schema))
    return '"' + schema + '".' + table


def _data_prefixes(bundle):
    """Accept the seven persistent directories plus anything the deployment added under data/."""
    with __import__("tarfile").open(Path(bundle) / "data.tar.gz", "r:gz") as archive:
        tops = {Path(member.name).parts[0] for member in archive.getmembers() if Path(member.name).parts}
    return tuple(sorted(tops))


def _first_line(text):
    if isinstance(text, bytes):
        text = text.decode("utf-8", "replace")
    lines = (text or "").strip().splitlines()
    return lines[0][:200] if lines else "no detail"


def build_parser():
    parser = argparse.ArgumentParser(prog="restore.py", description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)

    stage = sub.add_parser("prepare")
    stage.add_argument("--backup", required=True)
    stage.add_argument("--target", required=True)
    stage.add_argument("--old-project", required=True)
    stage.add_argument("--format-ledger-root")

    finish = sub.add_parser("finalize")
    finish.add_argument("--target", required=True)
    finish.add_argument("--plan")
    host = sub.add_parser("restore-host", help="restore the backed-up host ledger into a new directory")
    host.add_argument("--backup", required=True)
    host.add_argument("--target", required=True)
    host.add_argument("--install-dir", required=True)
    return parser


def main(argv):
    arguments = build_parser().parse_args(argv)
    try:
        if arguments.command == "prepare":
            plan = prepare(arguments.backup, arguments.target, arguments.old_project,format_ledger_root=arguments.format_ledger_root)
            opsutil.emit({"result": "OK", "command": "prepare", "target": plan["target"],
                          "restore_epoch": plan["restore_epoch"], "schema_version": plan["schema_version"],
                          "steps": plan["steps"]})
        elif arguments.command == "restore-host":
            target = restore_host(arguments.backup, arguments.target, install_dir=arguments.install_dir)
            opsutil.emit({"result": "OK", "command": "restore-host", "target": str(target)})
        else:
            opsutil.emit(finalize(arguments.target, arguments.plan))
    except opsutil.Rejected as refusal:
        return opsutil.refuse(refusal)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
