"""Public dependency pins cannot acquire private release evidence."""
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest

import public_dependencies as pins


class PublicDependenciesTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        for path in pins.INPUT_PATHS:
            target = self.root / path
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(b"approved build input\n")
        (self.root / "pom.xml").write_text(
            '<project xmlns="http://maven.apache.org/POM/4.0.0"><version>0.1.0</version></project>',
            encoding="utf-8")
        (self.root / "versions.lock.yaml").write_text("production_secret: DO_NOT_EXPORT", encoding="utf-8")
        (self.root / "contracts/release-contract.json").write_text(json.dumps({
            "schemaVersion": 1, "projectVersion": "0.1.0", "expectedSchemaVersion": 30,
            "helperApiVersion": 3}), encoding="utf-8")
        self.document = pins.snapshot(self.root, schema_version=30, helper_api_version=3)

    def save(self):
        path = self.root / "dependencies.lock.json"
        path.write_text(json.dumps(self.document), encoding="utf-8")
        return path

    def test_snapshot_excludes_private_ledger_and_detects_authority_drift(self):
        serialized = json.dumps(self.document)
        self.assertNotIn("DO_NOT_EXPORT", serialized)
        self.assertNotIn("versions.lock.yaml", serialized)
        path = self.save()
        pins.validate(path, 30, 3, self.root)
        (self.root / "frontend/package.json").write_text("changed dependency", encoding="utf-8")
        with self.assertRaisesRegex(pins.PinError, "drift"):
            pins.validate(path, 30, 3, self.root)

    def test_public_protocol_closure_needs_no_private_research_manifests(self):
        serialized = json.dumps(self.document)
        self.assertIn("protocols/public/manifest.json", serialized)
        self.assertNotIn("protocols/codebuddy/manifest.json", serialized)
        self.assertNotIn("protocols/codex/manifest.json", serialized)

    def test_unknown_private_field_is_rejected_even_when_json_is_valid(self):
        self.document["productionEvidence"] = {"sentinel": "DO_NOT_EXPORT"}
        with self.assertRaisesRegex(pins.PinError, "fields"):
            pins.validate(self.save(), 30, 3)

    def test_release_contract_mismatch_is_rejected(self):
        self.document["release"]["expectedSchemaVersion"] = 29
        with self.assertRaisesRegex(pins.PinError, "contract"):
            pins.validate(self.save(), 30, 3)

    def test_missing_duplicate_and_unapproved_inputs_are_rejected(self):
        for bad in (self.document["inputs"][:-1], self.document["inputs"] * 2,
                    [{"path": "../private", "sha256": "0" * 64}]):
            with self.subTest(inputs=bad):
                self.document["inputs"] = bad
                with self.assertRaises(pins.PinError):
                    pins.validate(self.save(), 30, 3)

    def test_duplicate_json_keys_are_rejected(self):
        path = self.save()
        path.write_text('{"schemaVersion":1,"schemaVersion":2}', encoding="utf-8")
        with self.assertRaisesRegex(pins.PinError, "duplicate"):
            pins.validate(path, 30, 3)

    def test_public_pin_cli_runs_without_private_systemd_packager(self):
        script = self.root / "ops/release/public_dependencies.py"
        script.parent.mkdir(parents=True)
        shutil.copyfile(Path(pins.__file__), script)
        result = subprocess.run([sys.executable, str(script), "--root", str(self.root), "--write"],
                                capture_output=True, text=True, encoding="utf-8")
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        pins.validate(self.root / "dependencies.lock.json", 30, 3, self.root)


class ExportedMigrationVersionTest(unittest.TestCase):
    def test_public_release_targets_the_highest_exported_flyway_version(self):
        root = Path(__file__).resolve().parents[2]
        contract = json.loads((root / "contracts/release-contract.json").read_bytes())
        migration_dir = root / "backend/persistence/src/main/resources/db/migration"
        versions = [int(p.name.split("__", 1)[0][1:]) for p in migration_dir.glob("V*__*.sql")]
        self.assertEqual(contract["expectedSchemaVersion"], max(versions))


if __name__ == "__main__":
    unittest.main()
