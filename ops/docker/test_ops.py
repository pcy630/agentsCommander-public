"""Tests for backup, upgrade and restore.

The fakes replace exactly two things: the `docker` CLI and the clock-derived names. Everything
else — the tar archives, the manifests, the digests, the property rewriting — is the real code,
so these tests exercise the refusals an operator will actually meet.
"""

from __future__ import annotations

import json
import io
import os
import socket
import sys
import tarfile
import tempfile
import unittest
from types import SimpleNamespace
from unittest.mock import patch
from pathlib import Path

HERE = Path(__file__).resolve().parent
for extra in (HERE, HERE / "install"):
    if str(extra) not in sys.path:
        sys.path.insert(0, str(extra))

import backup as backup_module  # noqa: E402
import install_init  # noqa: E402
import opsutil  # noqa: E402
import restore as restore_module  # noqa: E402
import restore_db_guard  # noqa: E402
import upgrade as upgrade_module  # noqa: E402

INSTALLATION = "install-1"
EPOCH = "a" * 64
OPERATION = "b" * 64


def completed(code=0, out=b"", err=b""):
    """`opsutil.run` returns (code, stdout, stderr); the fake matches that shape exactly."""
    return code, out, err


def restore_ownership_available():
    """A restore re-applies uid 10001 ownership, so it needs root or that uid.

    `docs/docker/backup-restore.md` states the same precondition: "`prepare` needs root (or uid
    10001)". A POSIX process running as anything else cannot exercise that path at all — it is
    refused — so the tests that walk it are skipped instead of failing on every unprivileged
    workstation and CI runner. The privileged path is exercised for real by the R8 drill on a
    host, and `RestorePreconditions` pins the refusal every other process receives.
    """
    return os.name != "posix" or not hasattr(os, "geteuid") or os.geteuid() in (0, 10001)


def install_tree(root, epoch=EPOCH, operation=OPERATION):
    root = Path(root)
    config = root / "config"
    data = root / "data"
    config.mkdir(parents=True)
    for name in ("projects", "attachments", "cli-home", "helper-state", "helper-sockets", "live", "logs"):
        (data / name).mkdir(parents=True)
    (data / "projects" / "demo.txt").write_text("project content", encoding="utf-8")
    (data / "attachments" / "a.bin").write_bytes(b"\x00\x01")
    (data / "logs" / "app.log").write_text("noise", encoding="utf-8")
    (data / "cli-home" / "state.json").write_text('{"loggedIn":true}', encoding="utf-8")

    values = {
        "installation.id": INSTALLATION,
        "deployment.id": "deployment-1",
        "storage.id": "storage-1",
        "restore.epoch": epoch,
        "install.operation": operation,
        "install.marker": str(config / "install.marker"),
        "trust.public-key": str(config / "trust-public.pem"),
        "evidence.root": str(config / "evidence"),
        "live.identity": str(data / "live" / "live.json"),
        "helper.executable": "/usr/bin/python3",
        "helper.script": "/opt/agentsmaster/runtime/run_helper.py",
        "helper.state-root": str(data / "helper-state"),
        "helper.socket-root": str(data / "helper-sockets"),
    }
    opsutil.write_properties(config / "install.properties", values, list(values))
    marker = {name: values[name] for name in
              ("installation.id", "deployment.id", "storage.id", "restore.epoch", "install.operation")}
    opsutil.write_properties(config / "install.marker", marker, list(marker))
    db = {"url": "jdbc:postgresql://db:5432/agentsmaster", "username": "am_app",
          "password": "not-a-real-secret", "schema": "agentsmaster"}
    opsutil.write_properties(config / "db.properties", db, list(db))
    (config / "auth.key").write_bytes(b"k" * 32)
    (config / "trust-public.pem").write_text("-----BEGIN PUBLIC KEY-----\nAAAA\n-----END PUBLIC KEY-----\n", encoding="ascii")
    (config / "evidence").mkdir()
    return root


class FakeDocker:
    """pg_dump returns bytes; psql reports one row; docker ps reports the containers we choose."""

    def __init__(self, dump=b"DUMP-CONTENT", running=(), psql_row="8|3|PINNED", restore_code=0):
        self.calls = []
        self.dump = dump
        self.running = list(running)
        self.psql_row = psql_row
        self.restore_code = restore_code

    def __call__(self, argv, timeout=1800, input_bytes=None):
        self.calls.append(list(argv))
        if argv[:2] == ["docker", "exec"] and "pg_dump" in argv:
            return completed(0, self.dump)
        if argv[:2] == ["docker", "ps"]:
            return completed(0, ("\n".join(self.running) + ("\n" if self.running else "")).encode())
        if argv[:3] == ["docker", "exec", "-i"]:
            return completed(self.restore_code, b"", b"pg_restore: error: simulated" if self.restore_code else b"")
        if argv[:2] == ["docker", "exec"] and "psql" in argv:
            return completed(0, (self.psql_row + "\n").encode())
        if argv[0] == "docker" and "compose" in argv:
            return completed(0, b"MIGRATION_MIGRATE_OK schema=agentsmaster from=27 to=28\n")
        return completed(1, b"", b"unexpected command")


class Harness(unittest.TestCase):
    def setUp(self):
        self.scratch = tempfile.TemporaryDirectory()
        self.root = Path(self.scratch.name)
        self.install = install_tree(self.root / "install")
        self.out = self.root / "backups"
        self.out.mkdir()
        if os.name == "posix":
            os.chmod(self.out, 0o700)
        self.docker = FakeDocker()
        self.fail_guard_check = False
        self.fail_guard_release = False
        self.project_paths = []
        archive_verifier = patch.object(
            backup_module.backup_host_guard, "verify_archived",
            side_effect=lambda install, host, operation, expected: backup_module.backup_host_guard.StoppedEvidence(**expected))
        archive_verifier.start()
        self.addCleanup(archive_verifier.stop)
        restore_binding = patch.object(restore_db_guard, "verify_restore_database", return_value=SimpleNamespace(
            container_id="9" * 64, daemon=backup_module.backup_db_guard.LocalDaemonBinding(
                "default", "unix:///socket", 1, 2, "engine")))
        restore_binding.start()
        self.addCleanup(restore_binding.stop)
        empty_database = patch.object(restore_db_guard, "verify_database_empty", return_value=None)
        empty_database.start()
        self.addCleanup(empty_database.stop)
        local_binding = patch.object(backup_module.backup_db_guard, "verify_local_daemon",
                                      return_value=backup_module.backup_db_guard.LocalDaemonBinding(
                                          "default", "unix:///socket", 1, 2, "engine"))
        local_binding.start()
        self.addCleanup(local_binding.stop)

    def tearDown(self):
        self.scratch.cleanup()

    def make_backup(self, **kwargs):
        output = kwargs.pop("output", self.out)
        host = kwargs.pop("host_root", None)
        if host is None:
            host = self.root / "default-host"
            host.mkdir(exist_ok=True)
            (host / "ledger.json").write_text("{}", encoding="ascii")
        stop = backup_module.backup_host_guard.StoppedEvidence(
            installation_id=INSTALLATION, deployment_id="deployment-1", storage_id="storage-1",
            restore_epoch=EPOCH, install_operation=OPERATION, operation_id="c" * 64,
            old_registration_digest="d" * 64, container_id="e" * 64, started_at="start",
            restart_count=0, engine_id="engine", host_ledger_id="f" * 64, key_id="1" * 64,
            certificate_digest="2" * 64, maintenance_revision=4, old_deployment_epoch=2,
            old_app_incarnation="incarnation", coverage="EMPTY", intent_set_hash="3" * 64,
            evidence_hash="4" * 64)
        snapshot = {"database": "agentsmaster", "schema_version": 28, "schema_failed_count": 0,
                    "project_paths": list(self.project_paths),
                    "deployment": {"installation_id": INSTALLATION, "deployment_id": "deployment-1",
                                   "storage_id": "storage-1", "restore_epoch": EPOCH,
                                   "install_operation_id": OPERATION, "trust_state": "PINNED",
                                   "registration_state": "COMMITTED", "current_registration": "d" * 64,
                                   "maintenance_operation": "c" * 64,
                                   "key_id": stop.key_id, "host_ledger_id": stop.host_ledger_id,
                                   "app_incarnation": stop.old_app_incarnation,
                                   "deployment_epoch": stop.old_deployment_epoch},
                    "maintenance": {"operation_id": "c" * 64, "old_registration_digest": "d" * 64,
                                    "state": "ACTIVE", "revision": stop.maintenance_revision, "coverage": stop.coverage,
                                    "intent_set_hash": stop.intent_set_hash}}
        harness = self
        class FakeLock:
            def __init__(self, *args, **options):
                self.snapshot = snapshot
            def __enter__(self):
                return self
            def check(self):
                if harness.fail_guard_check:
                    raise opsutil.Rejected("database lock session disconnected")
                return None
            def __exit__(self, *args):
                if harness.fail_guard_release and args[0] is None:
                    raise opsutil.Rejected("database lock session failed to commit")
                return False
        database = backup_module.backup_db_guard.DatabaseBinding("9" * 64, "start", 0, 100, "image", "engine",
                                                                 "e" * 64, "network", "agentsmaster",
                                                                 str(self.install / "config"), str(self.install / "data"))
        local_daemon = backup_module.backup_db_guard.LocalDaemonBinding("default", "unix:///socket", 1, 2, "engine")
        with patch.object(backup_module.backup_host_guard, "verify_stopped", return_value=stop), \
             patch.object(backup_module.backup_db_guard, "verify_db_binding", return_value=database), \
             patch.object(backup_module.backup_db_guard, "verify_local_daemon", return_value=local_daemon), \
             patch.object(backup_module.backup_db_guard, "BackupDbGuard", FakeLock):
            return backup_module.create(self.install, output, "release-1", 28, "c" * 64,
                                        host_root=host, pg_user="am_app",
                                        run=kwargs.pop("run", self.docker), **kwargs)


class Backup(Harness):
    def test_backup_refuses_an_unprepared_output_directory(self):
        missing = self.root / "not-created"
        with self.assertRaises(opsutil.Rejected):
            self.make_backup(output=missing)
        self.assertFalse(missing.exists())

    def test_transient_helper_socket_directory_is_excluded(self):
        (self.install / "data" / "helper-sockets" / "transient").write_text("transient", encoding="ascii")
        bundle, manifest = self.make_backup()
        with tarfile.open(bundle / "data.tar.gz") as archive:
            self.assertNotIn("helper-sockets/transient", archive.getnames())
        self.assertIn("helper-sockets", manifest["excluded"])

    def test_project_logs_are_not_mistaken_for_runtime_logs(self):
        logs = self.install / "data" / "projects" / "demo" / "logs"
        logs.mkdir(parents=True)
        (logs / "important.txt").write_text("project content", encoding="utf-8")
        bundle, _ = self.make_backup()
        with tarfile.open(bundle / "data.tar.gz") as archive:
            self.assertIn("projects/demo/logs/important.txt", archive.getnames())
            self.assertNotIn("logs/app.log", archive.getnames())

    @unittest.skipUnless(os.name == "posix", "Unix socket fixture requires POSIX")
    def test_live_helper_sockets_are_excluded_from_backup(self):
        sock = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        self.addCleanup(sock.close)
        sock.bind(str(self.install / "data" / "helper-sockets" / "live.sock"))
        bundle, manifest = self.make_backup()
        with tarfile.open(bundle / "data.tar.gz") as archive:
            self.assertFalse(any(name.startswith("helper-sockets/") for name in archive.getnames()))
        self.assertIn("helper-sockets", manifest["excluded"])

    def test_cli_runtime_staging_directory_is_excluded_from_the_archive(self):
        # The codex CLI stages argv[0] shims under $HOME/.codex/tmp/arg0/<random>/ on every run. The
        # rest of cli-home is the operator's login state and has to stay in the bundle.
        staging = self.install / "data" / "cli-home" / ".codex" / "tmp" / "arg0" / "codex-arg0abcdef"
        staging.mkdir(parents=True)
        (staging / "leftover").write_text("scratch", encoding="ascii")
        bundle, manifest = self.make_backup()
        with tarfile.open(bundle / "data.tar.gz") as archive:
            names = archive.getnames()
        self.assertFalse(any(name.startswith("cli-home/.codex/tmp/arg0") for name in names), names)
        self.assertIn("cli-home/state.json", names)
        self.assertIn("cli-home/.codex/tmp", names)
        self.assertIn("cli-home/.codex/tmp/arg0", manifest["excluded_paths"])

    @unittest.skipUnless(os.name == "posix", "symlink fixture requires POSIX")
    def test_cli_argv0_symlinks_in_the_staging_directory_do_not_refuse_the_backup(self):
        # Measured on the shipped image: four links to the same absolute in-image binary.
        staging = self.install / "data" / "cli-home" / ".codex" / "tmp" / "arg0" / "codex-arg0VpOPk8"
        staging.mkdir(parents=True)
        target = ("/opt/cli/node_modules/@openai/codex-linux-x64/vendor/x86_64-unknown-linux-musl"
                  "/bin/codex")
        for name in ("codex-linux-sandbox", "apply_patch", "codex-execve-wrapper", "applypatch"):
            os.symlink(target, staging / name)
        bundle, _ = self.make_backup()
        with tarfile.open(bundle / "data.tar.gz") as archive:
            names = archive.getnames()
        self.assertFalse(any(name.startswith("cli-home/.codex/tmp/arg0/") for name in names))
        self.assertIn("cli-home/state.json", names)

    def test_a_project_overlapping_the_cli_runtime_exclusion_is_refused(self):
        # Without this the new exclusion could publish a bundle that silently lost project content:
        # either because the project sits inside the skipped subtree, or because it sits above it.
        for kind, path in (
                ("inside", "/var/lib/agentsmaster/cli-home/.codex/tmp/arg0/proj"),
                ("above", "/var/lib/agentsmaster/cli-home/.codex/tmp")):
            with self.subTest(kind=kind):
                project = self.install / "data" / path.removeprefix("/var/lib/agentsmaster/")
                project.mkdir(parents=True, exist_ok=True)
                (project / "file.txt").write_text("project content", encoding="utf-8")
                self.project_paths = [path]
                with self.assertRaises(opsutil.Rejected):
                    self.make_backup()
                self.assertEqual(backup_module.list_bundles(self.out), [])
                self.assertFalse(any("pg_dump" in call for call in self.docker.calls), self.docker.calls)

    def test_cli_login_state_and_project_local_runtime_paths_are_preserved(self):
        # The exclusion is one exact subtree at the data root: persistent CLI state and a project's
        # own same-named path stay in the bundle, with their bytes.
        cli_state = self.install / "data" / "cli-home" / ".codex" / "auth.json"
        cli_state.parent.mkdir(parents=True, exist_ok=True)
        cli_state.write_text('{"token":"persisted"}', encoding="ascii")
        nested = self.install / "data" / "projects" / "demo" / ".codex" / "tmp" / "arg0" / "keep.txt"
        nested.parent.mkdir(parents=True)
        nested.write_text("project content", encoding="utf-8")
        bundle, _ = self.make_backup()
        with tarfile.open(bundle / "data.tar.gz") as archive:
            self.assertEqual(archive.extractfile("cli-home/.codex/auth.json").read(), b'{"token":"persisted"}')
            self.assertEqual(archive.extractfile("projects/demo/.codex/tmp/arg0/keep.txt").read(),
                             b"project content")

    def test_verify_judges_a_bundle_by_the_scope_it_declares(self):
        # A bundle written before this change declares no excluded_paths and really holds the files
        # under cli-home/.codex/tmp/arg0; verification must not retroactively refuse it, while the
        # same bundle declaring today's scope is judged by that scope.
        bundle, _ = self.make_backup()
        recorded = json.loads((bundle / "manifest.json").read_text(encoding="utf-8"))
        recorded["offline_evidence"]["database"]["project_paths"] = ["/var/lib/agentsmaster/cli-home"]
        recorded.pop("excluded_paths", None)
        (bundle / "manifest.json").write_text(json.dumps(recorded, indent=2, sort_keys=True) + "\n",
                                              encoding="ascii")
        self.assertEqual(backup_module.verify(bundle)["release_id"], "release-1")
        recorded["excluded_paths"] = ["cli-home/.codex/tmp/arg0"]
        (bundle / "manifest.json").write_text(json.dumps(recorded, indent=2, sort_keys=True) + "\n",
                                              encoding="ascii")
        with self.assertRaises(opsutil.Rejected):
            backup_module.verify(bundle)

    @unittest.skipUnless(os.name == "posix", "symlink fixture requires POSIX")
    def test_a_symlink_outside_the_cli_staging_directory_is_still_refused(self):
        os.symlink("/etc/passwd", self.install / "data" / "cli-home" / "escape")
        with self.assertRaises(opsutil.Rejected) as refused:
            self.make_backup()
        self.assertIn("backup source link is refused", str(refused.exception))
        self.assertEqual(backup_module.list_bundles(self.out), [])

    @unittest.skipUnless(os.name == "posix", "symlink fixture requires POSIX")
    def test_a_sibling_directory_sharing_the_staging_prefix_is_still_refused(self):
        # `arg0-backup` must not be treated as part of the excluded `arg0` subtree.
        neighbour = self.install / "data" / "cli-home" / ".codex" / "tmp" / "arg0-backup"
        neighbour.mkdir(parents=True)
        os.symlink("/etc/passwd", neighbour / "shim")
        with self.assertRaises(opsutil.Rejected) as refused:
            self.make_backup()
        self.assertIn("backup source link is refused", str(refused.exception))

    def test_backup_rejects_missing_host_evidence_without_creating_a_bundle(self):
        with self.assertRaises(opsutil.Rejected):
            backup_module.create(self.install, self.out, "release-1", 28, "c" * 64, run=self.docker)
        self.assertEqual(list(self.out.iterdir()), [])

    def test_fabricated_stop_evidence_is_refused_before_dump(self):
        with self.assertRaises(opsutil.Rejected):
            backup_module.create(self.install, self.out, "release-1", 28, "c" * 64,
                                 host_root=self._host(), pg_user="am_app", run=self.docker)
        self.assertFalse(any("pg_dump" in call for call in self.docker.calls))
        self.assertEqual(list(self.out.iterdir()), [])

    def test_disconnected_database_guard_never_publishes_a_backup(self):
        self.fail_guard_check = True
        with self.assertRaises(opsutil.Rejected):
            self.make_backup()
        self.assertEqual(backup_module.list_bundles(self.out), [])
        self.assertFalse(any((item / "manifest.json").exists() for item in self.out.iterdir()))

    def test_failed_database_commit_never_publishes_a_backup(self):
        self.fail_guard_release = True
        with self.assertRaises(opsutil.Rejected):
            self.make_backup()
        self.assertEqual(backup_module.list_bundles(self.out), [])
        self.assertFalse(any((item / "manifest.json").exists() for item in self.out.iterdir()))

    def test_failed_staging_directory_sync_does_not_publish_a_backup(self):
        with patch.object(opsutil, "fsync_directory", side_effect=OSError("simulated sync failure")):
            with self.assertRaises(opsutil.Rejected):
                self.make_backup()
        self.assertEqual(backup_module.list_bundles(self.out), [])

    def test_failed_publish_directory_sync_rolls_back_the_visible_bundle(self):
        def sync(path):
            if Path(path) == self.out:
                raise OSError("simulated output sync failure")
        with patch.object(opsutil, "fsync_directory", side_effect=sync):
            with self.assertRaises(opsutil.Rejected) as failure:
                self.make_backup()
        self.assertIn("publication uncertain", str(failure.exception))
        self.assertEqual(backup_module.list_bundles(self.out), [])

    def test_bundle_contains_the_state_a_restore_cannot_rebuild(self):
        bundle, manifest = self.make_backup(host_root=self._host())
        names = [entry["name"] for entry in manifest["artifacts"]]
        self.assertEqual(names, ["db.dump", "config.tar.gz", "data.tar.gz", "host.tar.gz"])
        with tarfile.open(bundle / "config.tar.gz") as archive:
            self.assertIn("auth.key", archive.getnames())
            self.assertIn("install.properties", archive.getnames())
        with tarfile.open(bundle / "data.tar.gz") as archive:
            self.assertIn("projects", archive.getnames())
            self.assertIn("cli-home/state.json", archive.getnames())
            self.assertNotIn("logs/app.log", archive.getnames())

    def test_logs_are_only_included_on_request(self):
        bundle, _ = self.make_backup(include_logs=True)
        with tarfile.open(bundle / "data.tar.gz") as archive:
            self.assertIn("logs/app.log", archive.getnames())

    @unittest.skipUnless(hasattr(os, "link"), "hard links unavailable")
    def test_backup_refuses_hard_links_which_restore_would_reject(self):
        original = self.install / "data" / "projects" / "demo.txt"
        linked = original.with_name("linked.txt")
        try:
            os.link(original, linked)
        except OSError:
            self.skipTest("hard links are unavailable on this filesystem")
        with self.assertRaises(opsutil.Rejected):
            self.make_backup()
        self.assertEqual(backup_module.list_bundles(self.out), [])

    def test_backup_refuses_registered_project_missing_from_archived_data(self):
        self.project_paths = ["/var/lib/agentsmaster/projects/missing"]
        with self.assertRaises(opsutil.Rejected):
            self.make_backup()
        self.assertFalse(any("pg_dump" in call for call in self.docker.calls))
        self.assertEqual(backup_module.list_bundles(self.out), [])

    def test_verify_rejects_archive_missing_a_registered_project_directory(self):
        project = self.install / "data" / "projects" / "demo"
        project.mkdir()
        self.project_paths = ["/var/lib/agentsmaster/projects/demo"]
        bundle, manifest = self.make_backup()
        archive = bundle / "data.tar.gz"
        with tarfile.open(archive, "w:gz") as output:
            info = tarfile.TarInfo("projects")
            info.type = tarfile.DIRTYPE
            output.addfile(info)
        entry = next(item for item in manifest["artifacts"] if item["name"] == "data.tar.gz")
        entry.update(bytes=archive.stat().st_size, sha256=opsutil.sha256_file(archive))
        opsutil.write_json(bundle / "manifest.json", manifest)
        with self.assertRaises(opsutil.Rejected):
            backup_module.verify(bundle)

    def test_a_backup_without_freeze_evidence_is_refused(self):
        with self.assertRaises(opsutil.Rejected):
            backup_module.create(self.install, self.out, "release-1", 28, "not-a-digest", run=self.docker)

    def test_a_backup_without_the_auth_key_is_refused(self):
        (self.install / "config" / "auth.key").unlink()
        with self.assertRaises(opsutil.Rejected):
            self.make_backup()

    def test_a_backup_with_an_invalid_auth_key_length_is_refused(self):
        for size in (16, 31, 33):
            with self.subTest(size=size):
                (self.install / "config" / "auth.key").write_bytes(b"x" * size)
                with self.assertRaises(opsutil.Rejected):
                    self.make_backup()
        self.assertEqual(backup_module.list_bundles(self.out), [])

    def test_a_backup_without_the_trusted_key_is_refused(self):
        (self.install / "config" / "trust-public.pem").unlink()
        with self.assertRaises(opsutil.Rejected):
            self.make_backup()

    def test_verify_recomputes_every_digest(self):
        bundle, manifest = self.make_backup()
        self.assertEqual(backup_module.verify(bundle)["release_id"], "release-1")
        (bundle / "db.dump").write_bytes(b"tampered")
        with self.assertRaises(opsutil.Rejected):
            backup_module.verify(bundle)

    def test_verify_refuses_duplicate_auth_key_archive_members(self):
        bundle, manifest = self.make_backup()
        path = bundle / "config.tar.gz"
        with tarfile.open(path, "r:gz") as source:
            saved = [(item, source.extractfile(item).read() if item.isfile() else None)
                     for item in source.getmembers()]
        with tarfile.open(path, "w:gz") as output:
            for member, payload in saved:
                output.addfile(member, io.BytesIO(payload) if payload is not None else None)
            duplicate = tarfile.TarInfo("auth.key")
            duplicate.size = 16
            output.addfile(duplicate, io.BytesIO(b"x" * 16))
        entry = next(item for item in manifest["artifacts"] if item["name"] == "config.tar.gz")
        entry.update(bytes=path.stat().st_size, sha256=opsutil.sha256_file(path))
        opsutil.write_json(bundle / "manifest.json", manifest)
        with self.assertRaises(opsutil.Rejected):
            backup_module.verify(bundle)

    def test_verify_refuses_invalid_archive_with_a_matching_checksum(self):
        bundle, manifest = self.make_backup()
        path = bundle / "config.tar.gz"
        path.write_bytes(b"not an archive")
        entry = next(item for item in manifest["artifacts"] if item["name"] == "config.tar.gz")
        entry.update(bytes=path.stat().st_size, sha256=opsutil.sha256_file(path))
        opsutil.write_json(bundle / "manifest.json", manifest)
        with self.assertRaises(opsutil.Rejected):
            backup_module.verify(bundle)

    def test_verify_refuses_forged_stop_operation_in_offline_evidence(self):
        bundle, manifest = self.make_backup()
        manifest["offline_evidence"]["stop"]["operation_id"] = "f" * 64
        opsutil.write_json(bundle / "manifest.json", manifest)
        with self.assertRaises(opsutil.Rejected):
            backup_module.verify(bundle)

    def test_legacy_bundle_is_labeled_without_asserting_offline_evidence(self):
        bundle, manifest = self.make_backup()
        del manifest["offline_evidence"]
        opsutil.write_json(bundle / "manifest.json", manifest)
        self.assertEqual(backup_module.verify(bundle)["evidence_assurance"], "legacy-unverified")

    def test_verify_detects_a_manifest_that_disagrees_with_the_archive(self):
        bundle, manifest = self.make_backup()
        manifest["installation"]["restore.epoch"] = "d" * 64
        opsutil.write_json(bundle / "manifest.json", manifest)
        with self.assertRaises(opsutil.Rejected):
            backup_module.verify(bundle)

    def test_list_reports_only_real_bundles(self):
        self.make_backup()
        (self.out / "not-a-backup").mkdir()
        bundles = backup_module.list_bundles(self.out)
        self.assertEqual(len(bundles), 1)

    def _host(self):
        host = self.root / "host"
        (host / "keys").mkdir(parents=True)
        (host / "keys" / "signing.key.pem").write_text("PRIVATE", encoding="ascii")
        (host / "ledger.json").write_text("{}", encoding="ascii")
        return host


@unittest.skipUnless(restore_ownership_available(),
                     "restore re-applies uid 10001 ownership; run as root (the R8 drill does)")
class Restore(Harness):
    def test_finalize_refuses_a_nonempty_database_before_writing(self):
        _, target, _ = self.prepared()
        self.docker.calls.clear()
        with patch.object(restore_db_guard, "verify_database_empty", side_effect=opsutil.Rejected("not empty")):
            with self.assertRaises(opsutil.Rejected):
                restore_module.finalize(target, run=self.docker)
        self.assertFalse(any("pg_restore" in call for call in self.docker.calls))
        self.assertFalse((target / ".restore-finalize-started").exists())

    @unittest.skipUnless(os.name == "posix" and hasattr(os, "geteuid") and os.geteuid() == 0,
                         "requires root for POSIX ownership restoration")
    def test_prepare_refuses_when_a_nested_file_cannot_be_chowned(self):
        bundle, _ = self.make_backup()
        target = self.root / "restored"
        real_chown = os.chown
        def chown(path, uid, gid, **kwargs):
            if Path(path).name == "demo.txt":
                raise OSError("simulated ownership failure")
            return real_chown(path, uid, gid, **kwargs)
        with patch.object(restore_module.os, "chown", side_effect=chown):
            with self.assertRaises(opsutil.Rejected):
                restore_module.prepare(bundle, target, old_project="agentsmaster", run=self.docker)

    def test_prepare_rejects_a_changed_local_docker_daemon(self):
        bundle, _ = self.make_backup()
        first = backup_module.backup_db_guard.LocalDaemonBinding("default", "unix:///socket", 1, 2, "engine")
        second = backup_module.backup_db_guard.LocalDaemonBinding("default", "unix:///socket", 1, 3, "engine")
        with patch.object(backup_module.backup_db_guard, "verify_local_daemon", side_effect=[first, second]):
            with self.assertRaises(opsutil.Rejected):
                restore_module.prepare(bundle, self.root / "restored", old_project="agentsmaster", run=self.docker)
        self.assertFalse((self.root / "restored").exists())

    def test_prepare_refuses_a_project_different_from_guarded_backup(self):
        bundle, _ = self.make_backup()
        with self.assertRaises(opsutil.Rejected):
            restore_module.prepare(bundle, self.root / "restored", old_project="other", run=self.docker)
        self.assertFalse((self.root / "restored").exists())

    def test_finalize_rejects_the_wrong_database_before_writing(self):
        _, target, _ = self.prepared()
        self.docker.calls.clear()
        with patch.object(restore_db_guard, "verify_restore_database", side_effect=opsutil.Rejected("wrong mount")):
            with self.assertRaises(opsutil.Rejected):
                restore_module.finalize(target, run=self.docker)
        self.assertFalse(any("pg_restore" in call for call in self.docker.calls))

    def test_finalize_refuses_a_previous_or_concurrent_attempt_before_writing(self):
        _, target, _ = self.prepared()
        (target / ".restore-finalize-started").write_text("attempt", encoding="ascii")
        self.docker.calls.clear()
        with self.assertRaises(opsutil.Rejected):
            restore_module.finalize(target, run=self.docker)
        self.assertFalse(any("pg_restore" in call for call in self.docker.calls))

    def test_finalize_syncs_its_exclusive_marker_before_database_write(self):
        _, target, _ = self.prepared()
        events = []
        def runner(argv, **kwargs):
            if "pg_restore" in argv:
                events.append("restore")
            return self.docker(argv, **kwargs)
        with patch.object(opsutil, "fsync_directory", create=True, side_effect=lambda path: events.append("sync")):
            restore_module.finalize(target, run=runner)
        self.assertEqual(events[:2], ["sync", "restore"])

    def test_finalize_refuses_marker_sync_failure_before_database_write(self):
        _, target, _ = self.prepared()
        self.docker.calls.clear()
        with patch.object(opsutil, "fsync_directory", side_effect=OSError("sync failure")):
            with self.assertRaises(opsutil.Rejected):
                restore_module.finalize(target, run=self.docker)
        self.assertFalse(any("pg_restore" in call for call in self.docker.calls))

    def test_finalize_never_drops_objects_and_stops_on_restore_errors(self):
        _, target, _ = self.prepared()
        restore_module.finalize(target, run=self.docker)
        command = next(call for call in self.docker.calls if "pg_restore" in call)
        self.assertNotIn("--clean", command)
        self.assertNotIn("--if-exists", command)
        self.assertIn("--exit-on-error", command)

    def test_prepare_refuses_an_existing_database_directory(self):
        bundle, _ = self.make_backup()
        target = self.root / "restored"
        (target / "db").mkdir(parents=True)
        (target / "db" / "keep").write_text("existing", encoding="utf-8")
        with self.assertRaises(opsutil.Rejected):
            restore_module.prepare(bundle, target, old_project="agentsmaster", run=self.docker)
        self.assertEqual((target / "db" / "keep").read_text(), "existing")

    def test_prepare_requires_an_explicit_project(self):
        bundle, _ = self.make_backup()
        with self.assertRaises(opsutil.Rejected):
            restore_module.prepare(bundle, self.root / "restored", run=self.docker)

    def test_host_archive_restores_into_a_new_private_directory(self):
        host = self._host()
        (host / "keys").mkdir()
        (host / "keys" / "signing.key.pem").write_text("PRIVATE", encoding="ascii")
        bundle, _ = self.make_backup(host_root=host)
        target = self.root / "restored-host"
        restore_module.restore_host(bundle, target, install_dir=self.install)
        self.assertEqual((target / "ledger.json").read_text(), "{}")
        self.assertEqual((target / "keys" / "signing.key.pem").read_text(), "PRIVATE")
        if os.name == "posix":
            self.assertEqual(target.stat().st_mode & 0o777, 0o700)

    def test_host_archive_never_overwrites_an_existing_directory(self):
        bundle, _ = self.make_backup(host_root=self._host())
        target = self.root / "restored-host"
        target.mkdir()
        (target / "keep").write_text("unchanged", encoding="utf-8")
        with self.assertRaises(opsutil.Rejected):
            restore_module.restore_host(bundle, target, install_dir=self.install)
        self.assertEqual((target / "keep").read_text(), "unchanged")

    def test_host_restore_refuses_a_bundle_without_host_artifact(self):
        bundle, manifest = self.make_backup()
        manifest["host_bundle"] = False
        manifest["artifacts"] = [item for item in manifest["artifacts"] if item["name"] != "host.tar.gz"]
        (bundle / "host.tar.gz").unlink()
        opsutil.write_json(bundle / "manifest.json", manifest)
        with self.assertRaises(opsutil.Rejected):
            restore_module.restore_host(bundle, self.root / "restored-host", install_dir=self.install)

    def test_host_restore_refuses_a_target_inside_the_backup(self):
        bundle, _ = self.make_backup(host_root=self._host())
        with self.assertRaises(opsutil.Rejected):
            restore_module.restore_host(bundle, bundle / "host", install_dir=self.install)
        self.assertFalse((bundle / "host").exists())

    def test_host_restore_refuses_private_keys_under_the_installation(self):
        bundle, _ = self.make_backup(host_root=self._host())
        target = self.install / "data" / "host-secrets"
        with self.assertRaises(opsutil.Rejected):
            restore_module.restore_host(bundle, target, install_dir=self.install)
        self.assertFalse(target.exists())

    def test_host_restore_refuses_links_even_with_a_matching_checksum(self):
        bundle, manifest = self.make_backup(host_root=self._host())
        archive_path = bundle / "host.tar.gz"
        with tarfile.open(archive_path, "w:gz") as archive:
            member = tarfile.TarInfo("escape")
            member.type = tarfile.SYMTYPE
            member.linkname = "../outside"
            archive.addfile(member)
        entry = next(item for item in manifest["artifacts"] if item["name"] == "host.tar.gz")
        entry.update(bytes=archive_path.stat().st_size, sha256=opsutil.sha256_file(archive_path))
        opsutil.write_json(bundle / "manifest.json", manifest)
        target = self.root / "restored-host"
        with self.assertRaises(opsutil.Rejected):
            restore_module.restore_host(bundle, target, install_dir=self.install)
        self.assertFalse(target.exists(), "archive verification must happen before creating the host target")

    def prepared(self, **kwargs):
        bundle, _ = self.make_backup(host_root=self._host())
        target = self.root / "restored"
        plan = restore_module.prepare(bundle, target, old_project="agentsmaster", run=kwargs.pop("run", self.docker))
        return bundle, target, plan

    def test_prepare_keeps_the_epoch_and_mints_a_new_operation(self):
        # The restore epoch is the one identity value the gate reconciles across the restored hold,
        # its death certificate and the installation; rotating it would permanently close the
        # environment, so only the operation is new here.
        _, target, plan = self.prepared()
        self.assertEqual(plan["restore_epoch"], EPOCH)
        self.assertNotEqual(plan["install_operation"], OPERATION)
        self.assertTrue(opsutil.is_hex64(plan["restore_epoch"]))
        values = opsutil.read_properties(target / "config" / "install.properties")
        self.assertEqual(values["restore.epoch"], plan["restore_epoch"])
        self.assertEqual(values["install.operation"], plan["install_operation"])
        marker = opsutil.read_properties(target / "config" / "install.marker")
        self.assertEqual(marker["restore.epoch"], plan["restore_epoch"])

    def test_prepare_moves_the_data_and_the_auth_key(self):
        _, target, _ = self.prepared()
        self.assertEqual((target / "data" / "projects" / "demo.txt").read_text(encoding="utf-8"), "project content")
        self.assertEqual((target / "config" / "auth.key").read_bytes(), b"k" * 32)

    def test_restore_refuses_while_the_old_environment_runs(self):
        bundle, _ = self.make_backup()
        docker = FakeDocker(running=["agentsmaster-app-1"])
        with self.assertRaises(opsutil.Rejected) as refused:
            restore_module.prepare(bundle, self.root / "restored", old_project="agentsmaster", run=docker)
        self.assertIn("still running", str(refused.exception))

    def test_restore_never_overwrites_an_installation(self):
        bundle, _ = self.make_backup()
        target = self.root / "restored"
        install_tree(target)
        with self.assertRaises(opsutil.Rejected):
            restore_module.prepare(bundle, target, old_project="agentsmaster", run=self.docker)

    def test_a_second_restore_into_the_same_target_is_refused(self):
        _, target, _ = self.prepared()
        bundle, _ = self.make_backup()
        with self.assertRaises(opsutil.Rejected):
            restore_module.prepare(bundle, target, old_project="agentsmaster", run=self.docker)

    def test_finalize_advances_the_epoch_and_never_resets_the_generation(self):
        _, target, plan = self.prepared()
        result = restore_module.finalize(target, run=self.docker)
        self.assertEqual(result["deployment_epoch"], 8)
        self.assertEqual(result["generation"], 3)
        self.assertEqual(result["trust_state"], "PINNED")
        statement = [call for call in self.docker.calls if "psql" in call][-1][-1]
        self.assertIn(plan["restore_epoch"], statement)
        self.assertNotIn("generation=", statement)
        self.assertNotIn("trust_state=", statement)

    def test_finalize_refuses_a_configuration_that_was_not_prepared(self):
        _, target, plan = self.prepared()
        values = opsutil.read_properties(target / "config" / "install.properties")
        values["restore.epoch"] = "e" * 64
        opsutil.write_properties(target / "config" / "install.properties", values, list(values))
        with self.assertRaises(opsutil.Rejected):
            restore_module.finalize(target, run=self.docker)

    def test_finalize_refuses_a_half_restore(self):
        _, target, _ = self.prepared()
        self.docker.restore_code = 1
        with self.assertRaises(opsutil.Rejected) as refused:
            restore_module.finalize(target, run=self.docker)
        self.assertIn("pg_restore failed", str(refused.exception))

    def test_finalize_refuses_when_the_row_was_not_updated(self):
        _, target, _ = self.prepared()
        self.docker.psql_row = ""
        with self.assertRaises(opsutil.Rejected):
            restore_module.finalize(target, run=self.docker)

    def test_the_plan_states_the_follow_up_maintenance_steps(self):
        """The plan must name the hold that came back, not a new one: the bundle froze the gate."""
        _, _, plan = self.prepared()
        text = " ".join(plan["steps"])
        self.assertEqual(plan["frozen_operation"], "c" * 64)
        self.assertIn("recover", text)
        self.assertIn("register", text)
        self.assertIn("queue/resume", text)

    def _host(self):
        host = self.root / "host"
        host.mkdir()
        (host / "ledger.json").write_text("{}", encoding="ascii")
        return host


class RestorePreconditions(Harness):
    """A process that is neither root nor uid 10001 must be refused, not half-restored.

    Only a real unprivileged POSIX process can prove this: the refusal is raised by the platform
    check itself, so faking the platform would fake the very thing under test. The two classes are
    complementary — wherever `Restore` runs, this one is skipped, and wherever `Restore` is skipped
    for lack of privilege, this one runs. Every platform executes exactly one of them.
    """

    @unittest.skipUnless(os.name == "posix" and not restore_ownership_available(),
                         "only an unprivileged POSIX process receives this refusal")
    def test_an_unprivileged_restore_names_the_ownership_it_cannot_apply(self):
        with self.assertRaises(opsutil.Rejected) as refusal:
            restore_module.repair_restored_tree(self.root / "restored")
        message = str(refusal.exception)
        self.assertIn("restore must run as root", message)
        self.assertIn(str(restore_module.layout.APP_UID), message)


class DocumentedContracts(unittest.TestCase):
    """The operator documents quote values this code enforces; a drift is a broken install.

    Both defects these pin were found by an independent reader following the documents only: the
    guide recommended a password generator whose output the init stage refuses, and the refusal table
    named a mode the init stage never creates.
    """

    DOCS = Path(__file__).resolve().parents[2] / "docs" / "docker"

    def test_the_install_guide_states_the_password_charset_the_init_stage_enforces(self):
        guide = (self.DOCS / "install.md").read_text(encoding="utf-8")
        self.assertIn(install_init.PASSWORD.pattern, guide)
        self.assertNotIn("openssl rand -base64", guide,
                         "base64 output contains characters the init stage refuses")

    def configuration_refusal_row(self):
        rows = [line for line in (self.DOCS / "troubleshooting.md").read_text(encoding="utf-8").splitlines()
                if "INSTALL_CONFIG_MISSING" in line]
        self.assertTrue(rows, "the refusal table no longer names INSTALL_CONFIG_MISSING")
        return rows[0]

    def assert_configuration_mode(self, row):
        # Public keys installed later legitimately use 0644. Check the two statements about
        # private configuration files, rather than forbidding that mode throughout the row.
        self.assertRegex(row, r"file's mode \(0600\b")
        self.assertRegex(row, r"every file in `config/` to 0600\b")

    def test_the_refusal_table_states_the_configuration_mode_the_init_stage_creates(self):
        self.assert_configuration_mode(self.configuration_refusal_row())

    def test_configuration_mode_drift_is_rejected_even_with_public_key_exceptions(self):
        row = self.configuration_refusal_row()
        self.assertIn("`config/trust-public.pem` at 0644", row)
        for correct in ("file's mode (0600", "every file in `config/` to 0600"):
            with self.subTest(statement=correct):
                incorrect = row.replace(correct, correct.replace("0600", "0644"))
                self.assertNotEqual(row, incorrect)
                with self.assertRaises(AssertionError):
                    self.assert_configuration_mode(incorrect)


class Cli(unittest.TestCase):
    def test_backup_refusal_exits_with_two(self):
        code = backup_module.main(["verify", "--backup", str(Path(tempfile.gettempdir()) / "definitely-missing")])
        self.assertEqual(code, 2)


if __name__ == "__main__":
    unittest.main()
