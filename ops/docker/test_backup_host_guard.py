"""Backup host evidence checks exercise real signed maintenance artifacts."""

import importlib
import json
import os
import sys
import tempfile
import unittest
from dataclasses import FrozenInstanceError, asdict
from pathlib import Path
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parent / "host"))
import host_maintenance
import opsutil
import protocol
from test_host_maintenance import FakeApp, FakeDocker, INSTALL


class Availability(unittest.TestCase):
    def test_backup_can_verify_the_stopped_environment(self):
        try:
            guard = importlib.import_module("backup_host_guard")
        except ModuleNotFoundError:
            guard = None
        self.assertIsNotNone(guard, "backup needs an independently verifiable stop guard")
        self.assertTrue(callable(getattr(guard, "verify_stopped", None)))


class StoppedGuard(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        self.install = self.root / "install"
        config = self.install / "config"
        evidence = config / "evidence"
        evidence.mkdir(parents=True)
        text = "\n".join([
            "installation.id=" + INSTALL["installation_id"],
            "deployment.id=" + INSTALL["deployment_id"],
            "storage.id=" + INSTALL["storage_id"],
            "restore.epoch=" + INSTALL["restore_epoch"],
            "install.operation=" + INSTALL["operation_id"], "",
        ])
        (config / "install.properties").write_text(text, encoding="utf-8")
        (config / "install.marker").write_text(text, encoding="utf-8")
        self.host = self.root / "host"
        self.docker = FakeDocker()
        self.app = FakeApp(evidence)
        self.tool = host_maintenance.HostTool(self.host, docker=self.docker,
                                             control_factory=lambda name: self.app)
        self.operation = "e" * 64
        with patch.object(host_maintenance, "emit"):
            self.tool.keygen(config / "install.properties", evidence)
            self.tool.install_trust(config / "install.properties")
            self.tool.register("app", evidence)
            self.tool.maint_begin("app", self.operation)
            self.tool.stop_and_certify("app", self.operation, evidence)

    def tearDown(self):
        self.temp.cleanup()

    def verify(self, **kwargs):
        return importlib.import_module("backup_host_guard").verify_stopped(
            self.install, self.host, self.operation, docker=self.docker, **kwargs)

    def rewrite_ledger(self, change):
        path = self.host / "ledger.json"
        state = json.loads(path.read_text(encoding="ascii"))
        change(state)
        protocol.publish(path, state)

    def test_exact_signed_stop_returns_stable_snapshot(self):
        first = self.verify()
        self.assertEqual(first.installation_id, INSTALL["installation_id"])
        self.assertEqual(first.install_operation, INSTALL["operation_id"])
        self.assertEqual(first.operation_id, self.operation)
        self.assertEqual(first.container_id, self.docker.container_id)
        self.assertEqual(first.started_at, self.docker.started_at)
        self.assertEqual(len(first.certificate_digest), 64)
        self.assertEqual(self.verify(previous=first), first)

    def test_unknown_or_uncertified_operation_is_refused(self):
        self.operation = "f" * 64
        with self.assertRaises(opsutil.Rejected):
            self.verify()

    def test_running_missing_replaced_or_restarted_container_is_refused(self):
        for case in ("running", "missing", "replaced", "restarted"):
            with self.subTest(case=case):
                docker = FakeDocker(running=False)
                if case == "running":
                    docker.running = True
                    docker.status = "running"
                elif case == "missing":
                    docker.vanish_on_stop = True
                elif case == "replaced":
                    docker.container_id = "f" * 64
                else:
                    docker.started_at = "2026-10-26T16:00:00.123456789Z"
                with self.assertRaises(opsutil.Rejected):
                    importlib.import_module("backup_host_guard").verify_stopped(
                        self.install, self.host, self.operation, docker=docker)

    def test_signed_certificate_tamper_is_refused(self):
        record = self.tool.ledger.operation(self.tool.ledger.load(), self.operation)
        path = self.install / "config" / "evidence" / (record["certificate_digest"] + ".json")
        body = json.loads(path.read_text(encoding="ascii"))
        body["signature"] = "0" * 128
        path.write_text(json.dumps(body), encoding="ascii")
        with self.assertRaises(opsutil.Rejected):
            self.verify()

    def test_untrusted_config_key_is_refused(self):
        _, another = protocol.generate_key(self.root / "other-keys")
        (self.install / "config" / "trust-public.pem").write_bytes(another.read_bytes())
        with self.assertRaises(opsutil.Rejected):
            self.verify()

    def test_missing_host_signing_key_is_refused(self):
        (self.host / "keys" / "signing.key.pem").unlink()
        with self.assertRaises(opsutil.Rejected):
            self.verify()

    def test_mismatched_host_signing_key_is_refused(self):
        private, _ = protocol.generate_key(self.root / "other-keys")
        (self.host / "keys" / "signing.key.pem").write_bytes(private.read_bytes())
        with self.assertRaises(opsutil.Rejected):
            self.verify()

    def test_installation_marker_mismatch_is_refused(self):
        path = self.install / "config" / "install.marker"
        path.write_text(path.read_text().replace("install-1", "other-install"))
        with self.assertRaises(opsutil.Rejected):
            self.verify()

    def test_record_or_registration_disagreement_is_refused(self):
        self.rewrite_ledger(lambda state: state["operations"][0].update(old_registration_digest="a" * 64))
        with self.assertRaises(opsutil.Rejected):
            self.verify()

    def test_second_check_refuses_restarted_container(self):
        first = self.verify()
        self.docker.started_at = "2026-10-26T16:00:00.123456789Z"
        with self.assertRaises(opsutil.Rejected):
            self.verify(previous=first)

    def test_validly_signed_certificate_for_wrong_operation_is_refused(self):
        record = self.tool.ledger.operation(self.tool.ledger.load(), self.operation)
        evidence = self.install / "config" / "evidence"
        path = evidence / (record["certificate_digest"] + ".json")
        payload = json.loads(path.read_text(encoding="ascii"))["payload"]
        payload["operation_id"] = "f" * 64
        signed = protocol.sign(payload, self.host / "keys" / "signing.key.pem")
        digest = protocol.publish_evidence(evidence, signed)
        self.rewrite_ledger(lambda state: state["operations"][0].update(certificate_digest=digest))
        with self.assertRaises(opsutil.Rejected):
            self.verify()

    def test_missing_stop_observation_is_refused(self):
        record = self.tool.ledger.operation(self.tool.ledger.load(), self.operation)
        (self.host / "journal" / "observations" / (record["after_observation"] + ".json")).unlink()
        with self.assertRaises(opsutil.Rejected):
            self.verify()

    def test_replacement_using_the_original_name_is_refused(self):
        original_inspect = self.docker.inspect

        def inspect(name):
            observation = original_inspect(name)
            if name == "app":
                observation.container_id = "f" * 64
            return observation

        self.docker.inspect = inspect
        with self.assertRaises(opsutil.Rejected):
            self.verify()

    def test_wrong_daemon_is_refused(self):
        self.docker.engine_id = lambda: "different-engine"
        with self.assertRaises(opsutil.Rejected):
            self.verify()

    def test_snapshot_is_immutable_and_guard_does_not_reenter_or_write_ledger(self):
        path = self.host / "ledger.json"
        before = path.read_bytes()
        with self.tool.ledger.locked():
            snapshot = self.verify()
        self.assertEqual(path.read_bytes(), before)
        with self.assertRaises(FrozenInstanceError):
            snapshot.container_id = "f" * 64

    def test_linked_host_observation_directory_is_refused(self):
        original = self.host / "journal"
        moved = self.host / "saved-journal"
        original.rename(moved)
        try:
            os.symlink(moved, original, target_is_directory=True)
        except OSError:
            self.skipTest("creating directory symlinks is unavailable")
        with self.assertRaises(opsutil.Rejected):
            self.verify()

    def test_archive_verification_needs_no_docker_and_matches_manifest_evidence(self):
        guard = importlib.import_module("backup_host_guard")
        verifier = getattr(guard, "verify_archived", None)
        self.assertTrue(callable(verifier), "backups need archive-only verification")
        original = self.verify()
        with patch.object(guard.docker_host, "Docker", side_effect=AssertionError("must not inspect live Docker")):
            self.assertEqual(verifier(self.install, self.host, self.operation, asdict(original)), original)

    def test_archive_rejects_mismatched_missing_or_extra_manifest_fields(self):
        guard = importlib.import_module("backup_host_guard")
        verifier = getattr(guard, "verify_archived", None)
        self.assertTrue(callable(verifier), "backups need archive-only verification")
        expected = asdict(self.verify())
        for bad in (dict(expected, container_id="f" * 64),
                    {k: v for k, v in expected.items() if k != "certificate_digest"},
                    dict(expected, extra="unused"), dict(expected, maintenance_revision=True)):
            with self.subTest(bad=bad):
                with self.assertRaises(opsutil.Rejected):
                    verifier(self.install, self.host, self.operation, bad)

    def test_archive_rejects_tampered_stop_signature(self):
        guard = importlib.import_module("backup_host_guard")
        verifier = getattr(guard, "verify_archived", None)
        self.assertTrue(callable(verifier), "backups need archive-only verification")
        expected = asdict(self.verify())
        path = self.install / "config" / "evidence" / (expected["certificate_digest"] + ".json")
        body = json.loads(path.read_text(encoding="ascii"))
        body["signature"] = "0" * 128
        path.write_text(json.dumps(body), encoding="ascii")
        with self.assertRaises(opsutil.Rejected):
            verifier(self.install, self.host, self.operation, expected)

    def test_archive_evidence_verifies_after_real_tar_roundtrip(self):
        guard = importlib.import_module("backup_host_guard")
        original = self.verify()
        extracted = self.root / "extracted"
        extracted.mkdir()
        config_tar, host_tar = self.root / "config.tar.gz", self.root / "host.tar.gz"
        opsutil.archive(self.install / "config", config_tar)
        opsutil.archive(self.host, host_tar, exclude=("ledger.lock",))
        opsutil.extract(config_tar, extracted / "config")
        restored_host = self.root / "restored-host"
        opsutil.extract(host_tar, restored_host)
        with patch.object(guard.docker_host, "Docker", side_effect=AssertionError("must not inspect live Docker")):
            self.assertEqual(guard.verify_archived(extracted, restored_host, self.operation, asdict(original)), original)
