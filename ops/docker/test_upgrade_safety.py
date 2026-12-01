"""Regression checks for the upgrade command's refusal boundaries."""

import sys
import tempfile
import unittest
import json
import hashlib
import dataclasses
import contextlib
from unittest import mock
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import opsutil
import upgrade


class UpgradeSafety(unittest.TestCase):
    def test_preflight_refuses_legacy_backup_despite_its_valid_operation(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "config").mkdir()
            (root / "config" / "install.properties").write_text("installation.id=test\n")
            release = root / "release.json"
            release.write_text(json.dumps({"manifestVersion": 1, "releaseId": "r", "sourceCommit": "0" * 40,
                                           "expectedSchemaVersion": 29, "helperApiVersion": 2}))
            legacy = {"schema_version": 28, "installation": {"installation.id": "test"},
                      "frozen_operation": "a" * 64, "evidence_assurance": "legacy-unverified"}
            with mock.patch.object(upgrade.backup_module, "verify", return_value=legacy):
                with self.assertRaises(opsutil.Rejected):
                    upgrade.preflight(root, release, root / "backup")

    def test_apply_without_an_authenticated_backup_and_target_is_refused(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "config").mkdir()
            (root / "config" / "install.properties").write_text("installation.id=test\n")
            calls = []

            def docker(argv, **kwargs):
                calls.append(argv)
                return 0, b"MIGRATION_MIGRATE_OK\n", b""

            with self.assertRaises(opsutil.Rejected):
                upgrade.apply(root, root / "compose.yaml", 27, 28, run=docker)
            self.assertEqual([], calls)


@dataclasses.dataclass(frozen=True)
class _Stop:
    container_id: str = "a" * 64
    engine_id: str = "engine"
    operation_id: str = "b" * 64
    old_registration_digest: str = "c" * 64


@dataclasses.dataclass(frozen=True)
class _Local:
    engine_id: str = "engine"


@dataclasses.dataclass(frozen=True)
class _Database:
    container_id: str = "d" * 64
    engine_id: str = "engine"
    network_id: str = "e" * 64
    config_source: str = "/private/config"
    project: str = "project"


class BoundUpgrade(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        (self.root / "config").mkdir()
        (self.root / "host").mkdir()
        self.identity = {key: "value-" + key for key in upgrade.backup_module.IDENTITY_KEYS}
        (self.root / "config" / "install.properties").write_text(
            "".join(k + "=" + v + "\n" for k, v in self.identity.items()))
        (self.root / "config" / "db.properties").write_text(
            "url=jdbc:postgresql://db:5432/example\nusername=operator\nschema=am\n")
        self.release = {"manifestVersion": 1, "releaseId": "r2", "sourceCommit": "f" * 40,
                        "expectedSchemaVersion": 29, "helperApiVersion": 2,
                        "appImageId": "sha256:" + "1" * 64,
                        "gatewayImageId": "sha256:" + "2" * 64}
        self.release_path = self.root / "release.json"
        self.write_release()
        self.stop, self.local, self.database = _Stop(), _Local(), _Database()
        self.snapshot = {"schema_version": 28, "deployment": {}, "maintenance": {}}
        self.bundle = {"evidence_assurance": "internally-consistent-not-origin-authenticated",
                       "schema_version": 28, "installation": self.identity,
                       "pg": {"container": "project-db-1", "database": "example", "user": "operator"},
                       "frozen_operation": self.stop.operation_id,
                       "offline_evidence": {"stop": dataclasses.asdict(self.stop),
                           "local_daemon": dataclasses.asdict(self.local),
                           "database_binding": dataclasses.asdict(self.database), "database": self.snapshot}}
        self.calls = []
        self.additional_running_container = False
        self.stack = contextlib.ExitStack()
        self.addCleanup(self.stack.close)
        self.stack.enter_context(mock.patch.object(upgrade.backup_module, "verify", side_effect=lambda _: self.bundle))
        self.stack.enter_context(mock.patch.object(upgrade.backup_module, "_match_evidence"))
        self.stack.enter_context(mock.patch.object(upgrade.backup_host_guard.ledger.Ledger, "locked",
                                                 return_value=contextlib.nullcontext()))
        self.stack.enter_context(mock.patch.object(upgrade.backup_host_guard, "verify_stopped", return_value=self.stop))
        self.stack.enter_context(mock.patch.object(upgrade.backup_db_guard, "verify_local_daemon", return_value=self.local))
        self.stack.enter_context(mock.patch.object(upgrade.backup_db_guard, "verify_db_binding", return_value=self.database))
        owner = self

        class Guard:
            def __init__(self, *args, expected_schema_version):
                self.snapshot = dict(owner.snapshot, schema_version=expected_schema_version)
            def __enter__(self):
                return self
            def check(self):
                pass
            def __exit__(self, *args):
                pass

        self.stack.enter_context(mock.patch.object(upgrade.backup_db_guard, "BackupDbGuard", Guard))

    def write_release(self):
        raw = json.dumps(self.release).encode()
        self.release_path.write_bytes(raw)
        self.digest = hashlib.sha256(raw).hexdigest()

    def docker(self, argv, **kwargs):
        self.calls.append(argv)
        if argv[1:3] == ["image", "inspect"]:
            return 0, (argv[3] + "\n").encode(), b""
        if argv[1] == "ps":
            result = self.database.container_id + "\n"
            if self.additional_running_container:
                result += "f" * 64 + "\n"
            return 0, result.encode(), b""
        return 0, b"MIGRATION_MIGRATE_OK\n", b""

    def invoke(self, apply=False):
        options = dict(host_root=self.root / "host", manifest_sha256=self.digest, run=self.docker)
        if apply:
            return upgrade.apply(self.root, backup=self.root / "bundle", release_manifest=self.release_path,
                                 **options)
        return upgrade.preflight(self.root, self.release_path, self.root / "bundle", **options)

    def test_migration_uses_verified_image_network_and_schema(self):
        self.assertEqual(29, self.invoke(apply=True)["to"])
        argv = next(call for call in self.calls if call[1] == "run")
        self.assertEqual("run", argv[1])
        self.assertEqual(self.release["appImageId"], argv[argv.index("--entrypoint") + 2])
        self.assertEqual(self.database.network_id, argv[argv.index("--network") + 1])
        self.assertEqual(["--expected-from", "28", "--expected-to", "29"], argv[-4:])

    def test_migration_container_is_attributed_to_its_project_for_timeout_recovery(self):
        self.invoke(apply=True)
        argv = next(call for call in self.calls if call[1] == "run")
        self.assertIn("com.docker.compose.project=project", argv)

    def test_migration_failure_names_the_last_stderr_line(self):
        def docker(argv, **kwargs):
            if argv[1] == "run":
                return 1, b"", b"first line\nMIGRATION_REFUSED expected_from mismatch\n"
            return self.docker(argv, **kwargs)

        with self.assertRaises(opsutil.Rejected) as refused:
            upgrade.apply(self.root, backup=self.root / "bundle", release_manifest=self.release_path,
                          host_root=self.root / "host", manifest_sha256=self.digest, run=docker)
        self.assertIn("MIGRATION_REFUSED expected_from mismatch", str(refused.exception))

    def test_timeout_reports_a_possibly_running_migration_container(self):
        identifier = "9" * 64

        def docker(argv, **kwargs):
            if argv[1] == "run":
                Path(argv[argv.index("--cidfile") + 1]).write_text(identifier + "\n")
                raise opsutil.Rejected("command unavailable: docker")
            if argv[1:3] == ["inspect", "--type"]:
                return 0, b"running\n", b""
            return self.docker(argv, **kwargs)

        with self.assertRaises(opsutil.Rejected) as refused:
            upgrade.apply(self.root, backup=self.root / "bundle", release_manifest=self.release_path,
                          host_root=self.root / "host", manifest_sha256=self.digest, run=docker)
        self.assertIn("migration container " + identifier[:12] + " is running", str(refused.exception))

    def test_manifest_change_is_rejected_before_migration(self):
        self.release_path.write_text("{}")
        with self.assertRaises(opsutil.Rejected):
            self.invoke(apply=True)
        self.assertEqual([], self.calls)

    def test_changed_live_database_snapshot_is_refused(self):
        self.bundle["offline_evidence"]["database"] = dict(self.snapshot, maintenance={"state": "other"})
        with self.assertRaises(opsutil.Rejected):
            self.invoke(apply=True)
        self.assertFalse(any(c[1] == "run" for c in self.calls))

    def test_replaced_database_identity_is_refused(self):
        self.bundle["offline_evidence"]["database_binding"] = dict(dataclasses.asdict(self.database),
                                                                    container_id="0" * 64)
        with self.assertRaises(opsutil.Rejected):
            self.invoke(apply=True)
        self.assertEqual([], self.calls)

    def test_changed_target_image_is_rejected_before_migration(self):
        def wrong_image(argv, **kwargs):
            return 0, b"sha256:wrong\n", b""
        with mock.patch.object(self, "docker", side_effect=wrong_image):
            with self.assertRaises(opsutil.Rejected):
                self.invoke(apply=True)

    def test_downgrade_is_refused(self):
        self.release["expectedSchemaVersion"] = 27
        self.write_release()
        with self.assertRaises(opsutil.Rejected):
            self.invoke(apply=True)
        self.assertEqual([], self.calls)

    def test_backup_from_another_installation_is_refused(self):
        self.bundle["installation"] = dict(self.identity, **{"installation.id": "another"})
        with self.assertRaises(opsutil.Rejected):
            self.invoke(apply=True)
        self.assertEqual([], self.calls)

    def test_damaged_backup_is_refused(self):
        with mock.patch.object(upgrade.backup_module, "verify", side_effect=opsutil.Rejected("bad backup")):
            with self.assertRaises(opsutil.Rejected):
                self.invoke(apply=True)
        self.assertEqual([], self.calls)

    def test_migration_failure_and_missing_marker_are_refused(self):
        original = self.docker
        for code, output in ((1, b"MIGRATION_MIGRATE_OK"), (0, b"no success marker")):
            def failing(argv, **kwargs):
                if argv[1:3] == ["image", "inspect"] or argv[1] == "ps":
                    return original(argv, **kwargs)
                return code, output, b""
            with self.subTest(code=code), mock.patch.object(self, "docker", side_effect=failing):
                with self.assertRaises(opsutil.Rejected):
                    self.invoke(apply=True)

    def test_changed_daemon_after_migration_is_refused(self):
        with mock.patch.object(upgrade.backup_db_guard, "verify_local_daemon",
                               side_effect=[self.local, self.local, _Local("other")]):
            with self.assertRaises(opsutil.Rejected):
                self.invoke(apply=True)

    def test_duplicate_manifest_fields_are_refused(self):
        raw = b'{"manifestVersion":1,"manifestVersion":1}'
        self.release_path.write_bytes(raw)
        self.digest = hashlib.sha256(raw).hexdigest()
        with self.assertRaises(opsutil.Rejected):
            self.invoke(apply=True)
        self.assertEqual([], self.calls)

    def test_other_running_project_container_is_refused_before_migration(self):
        self.additional_running_container = True
        with self.assertRaises(opsutil.Rejected):
            self.invoke(apply=True)
        self.assertFalse(any(c[1] == "run" for c in self.calls))


if __name__ == "__main__":
    unittest.main()
