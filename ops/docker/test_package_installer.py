"""Tests for the install package assembler."""

from __future__ import annotations

import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
if str(HERE) not in sys.path:
    sys.path.insert(0, str(HERE))

import package_installer  # noqa: E402


class Fixture(unittest.TestCase):
    def git(self, *arguments):
        completed = subprocess.run(("git", "-C", str(self.repo), *arguments), capture_output=True, text=True,
                                   check=True)
        return completed.stdout.strip()

    def setUp(self):
        self.scratch = tempfile.TemporaryDirectory()
        self.repo = Path(self.scratch.name) / "repo"
        self.out = Path(self.scratch.name) / "out"
        self.out.mkdir()
        for source, _ in package_installer.ENTRIES:
            path = self.repo / source
            if source.endswith("/"):
                path.mkdir(parents=True, exist_ok=True)
                continue
            if "." not in Path(source).name and not source.endswith(".json"):
                path.mkdir(parents=True, exist_ok=True)
            else:
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text("placeholder for " + source + "\n", encoding="ascii")
        (self.repo / "docs/docker").mkdir(parents=True, exist_ok=True)
        (self.repo / "contracts/release-contract.json").write_text('{"expectedSchemaVersion": 54}\n', encoding="ascii")
        (self.repo / "ops/docker/.env.example").write_text("AGENTSMASTER_SCHEMA_VERSION=54\n", encoding="ascii")
        (self.repo / "docs/docker/install.md").write_text("# install\n", encoding="ascii")
        (self.repo / "ops/docker/install/install_init.py").write_text("print('init')\n", encoding="ascii")
        (self.repo / "ops/docker/install/__pycache__").mkdir(parents=True, exist_ok=True)
        (self.repo / "ops/docker/install/__pycache__/x.pyc").write_bytes(b"\x00")
        (self.repo / "ops/docker/host").mkdir(parents=True, exist_ok=True)
        (self.repo / "ops/docker/host/host_maintenance.py").write_text("print('host')\n", encoding="ascii")
        (self.repo / "ops/docker/gateway").mkdir(parents=True, exist_ok=True)
        (self.repo / "ops/docker/gateway/nginx.conf").write_text("server {}\n", encoding="ascii")


class Build(Fixture):
    def test_package_rejects_example_schema_drift_before_writing(self):
        (self.repo / "ops/docker/.env.example").write_text("AGENTSMASTER_SCHEMA_VERSION=34\n", encoding="ascii")
        with self.assertRaisesRegex(package_installer.Rejected, "does not match the release contract"):
            package_installer.build(self.repo, self.out, "1.0.0", "img:1")
        self.assertEqual(list(self.out.iterdir()), [])

    def test_public_source_manifest_includes_backup_guard_dependencies(self):
        manifest = json.loads((HERE.parents[1] / "ops/opensource/manifest.json").read_text(encoding="utf-8"))
        paths = {item["path"] for item in manifest["files"]}
        self.assertTrue({"ops/docker/backup_db_guard.py", "ops/docker/backup_host_guard.py", "ops/docker/restore_db_guard.py",
                         "ops/docker/test_backup_db_guard.py", "ops/docker/test_backup_host_guard.py",
                         "ops/docker/test_backup_db_guard_integration.py", "ops/docker/test_restore_db_guard.py"}.issubset(paths))

    def test_package_includes_offline_backup_guards(self):
        for name in ("backup_db_guard.py", "backup_host_guard.py", "restore_db_guard.py"):
            (self.repo / "ops/docker" / name).write_text("# backup guard\n", encoding="ascii")
        target, _ = package_installer.build(self.repo, self.out, "1.0.0", "img:1")
        for name in ("backup_db_guard.py", "backup_host_guard.py", "restore_db_guard.py"):
            self.assertTrue((target / "tools" / name).is_file())
        package_installer.verify(target)

    def test_package_carries_format_role_tools(self):
        target, _ = package_installer.build(self.repo, self.out, "1.0.0", "img:1")
        self.assertTrue((target / "compose.role-installer.yaml").is_file())
        for name in ("role_policy.py", "offline_roles.py"):
            self.assertTrue((target / "tools" / name).is_file())
        package_installer.verify(target)

    def test_package_carries_its_manifest_and_checksums(self):
        target, count = package_installer.build(self.repo, self.out, "1.0.0", "ghcr.io/example/agentscommander:1.0.0")
        self.assertTrue((target / "release.json").is_file())
        self.assertTrue((target / "SHA256SUMS").is_file())
        body = json.loads((target / "release.json").read_text(encoding="ascii"))
        self.assertEqual(body["image"], "ghcr.io/example/agentscommander:1.0.0")
        self.assertEqual(body["version"], "1.0.0")
        self.assertGreater(count, 5)

    def test_the_package_records_the_commit_and_entry_digest_it_was_built_from(self):
        self.git("init", "-q")
        self.git("add", "-A")
        self.git("-c", "user.name=t", "-c", "user.email=t@example.invalid", "commit", "-q", "-m", "fixture")
        target, _ = package_installer.build(self.repo, self.out, "1.0.0", "img:1")
        body = json.loads((target / "release.json").read_text(encoding="ascii"))
        self.assertTrue(body["source"]["git"])
        self.assertEqual(body["source"]["commit"], self.git("rev-parse", "HEAD"))
        self.assertFalse(body["source"]["dirty"])
        self.assertEqual(64, len(body["entries"]["sha256"]))
        self.assertGreater(body["entries"]["count"], 5)

    def test_a_modified_tracked_file_is_recorded_as_dirty(self):
        self.git("init", "-q")
        self.git("add", "-A")
        self.git("-c", "user.name=t", "-c", "user.email=t@example.invalid", "commit", "-q", "-m", "fixture")
        (self.repo / "docs/docker/install.md").write_text("# install, corrected after the commit\n", encoding="ascii")
        target, _ = package_installer.build(self.repo, self.out, "1.0.0", "img:1")
        body = json.loads((target / "release.json").read_text(encoding="ascii"))
        self.assertTrue(body["source"]["dirty"])

    def test_the_entry_digest_moves_when_one_packaged_file_changes(self):
        first, _ = package_installer.build(self.repo, self.out, "1.0.0", "img:1")
        digest_one = json.loads((first / "release.json").read_text(encoding="ascii"))["entries"]["sha256"]
        (self.repo / "docs/docker/install.md").write_text("# install, rewritten\n", encoding="ascii")
        second, _ = package_installer.build(self.repo, self.out, "1.0.1", "img:1")
        digest_two = json.loads((second / "release.json").read_text(encoding="ascii"))["entries"]["sha256"]
        self.assertNotEqual(digest_one, digest_two)

    def test_caches_and_private_tests_do_not_travel(self):
        target, _ = package_installer.build(self.repo, self.out, "1.0.0", "img:1")
        names = {path.relative_to(target).as_posix() for path in target.rglob("*") if path.is_file()}
        self.assertFalse(any("__pycache__" in name for name in names))
        self.assertFalse(any(name.endswith(".pyc") for name in names))
        self.assertIn("tools/host/host_maintenance.py", names)
        self.assertIn("compose.yaml", names)

    def test_an_existing_package_is_never_appended_to(self):
        package_installer.build(self.repo, self.out, "1.0.0", "img:1")
        with self.assertRaises(package_installer.Rejected):
            package_installer.build(self.repo, self.out, "1.0.0", "img:1")

    def test_a_missing_entry_is_a_refusal_not_a_partial_package(self):
        (self.repo / "ops/docker/compose.yaml").unlink()
        with self.assertRaises(package_installer.Rejected):
            package_installer.build(self.repo, self.out, "1.0.0", "img:1")

    def test_a_plain_version_is_required(self):
        with self.assertRaises(package_installer.Rejected):
            package_installer.build(self.repo, self.out, "../escape", "img:1")


class Verify(Fixture):
    def built(self):
        return package_installer.build(self.repo, self.out, "1.0.0", "img:1")[0]

    def test_a_clean_package_verifies(self):
        body, count = package_installer.verify(self.built())
        self.assertEqual(body["version"], "1.0.0")
        self.assertGreater(count, 5)

    def test_an_edited_file_is_refused(self):
        target = self.built()
        (target / "compose.yaml").write_text("tampered\n", encoding="ascii")
        with self.assertRaises(package_installer.Rejected):
            package_installer.verify(target)

    def test_a_smuggled_file_is_refused(self):
        target = self.built()
        (target / "extra.py").write_text("x\n", encoding="ascii")
        with self.assertRaises(package_installer.Rejected):
            package_installer.verify(target)

    def test_a_removed_file_is_refused(self):
        target = self.built()
        (target / "compose.yaml").unlink()
        with self.assertRaises(package_installer.Rejected):
            package_installer.verify(target)

    def test_cli_exit_codes(self):
        target = self.built()
        self.assertEqual(package_installer.main(["verify", "--package", str(target)]), 0)
        (target / "compose.yaml").write_text("x", encoding="ascii")
        self.assertEqual(package_installer.main(["verify", "--package", str(target)]), 2)


if __name__ == "__main__":
    unittest.main()
