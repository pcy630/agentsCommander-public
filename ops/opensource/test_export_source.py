"""Real-Git contract tests. No Maven, network, or source checkout required."""
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import shlex
import stat
import subprocess
import sys
import tempfile
import unittest
from unittest import mock


SCRIPT = Path(__file__).with_name("export_source.py")
METADATA = ".opensource-export.json"


class ExportTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.repo = self.root / "private repo"
        self.repo.mkdir()
        self.git("init", "-q")
        self.git("config", "user.email", "fixture@example.invalid")
        self.git("config", "user.name", "Fixture")
        self.git("config", "core.autocrlf", "false")
        self.put("src/hello.bin", b"\x00hello\r\n\xff")
        self.put("src/space \u4e2d\u6587.sh", b"#!/bin/sh\necho approved\n")
        self.put("private/history.txt", b"PRIVATE-HISTORY-SENTINEL")
        self.rules(["src/hello.bin", "src/space \u4e2d\u6587.sh"])
        self.sha = self.commit()
        self.git("update-index", "--chmod=+x", "src/space \u4e2d\u6587.sh")
        self.git("commit", "-qm", "executable")
        self.sha = self.git("rev-parse", "HEAD").strip()
        self.out = self.root / "public"

    def git(self, *args, data=None):
        result = subprocess.run(["git", "-C", str(self.repo), *args], input=data,
                                stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        if result.returncode:
            self.fail(result.stderr.decode("utf-8", "replace"))
        return result.stdout.decode("utf-8").strip()

    def put(self, path, data):
        target = self.repo / path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(data)

    def rules(self, paths):
        rules = {"schemaVersion": 1, "policyVersion": "fixture-1", "files": [
            {"path": p, "purpose": "test approved source", "review": "fixture-reviewed"}
            for p in paths]}
        self.put("rules.json", json.dumps(rules, ensure_ascii=False).encode())

    def commit(self):
        self.git("add", "--all")
        self.git("commit", "-qm", "fixture")
        return self.git("rev-parse", "HEAD")

    def run_cli(self, *args):
        return subprocess.run([sys.executable, str(SCRIPT), *map(str, args)],
                              stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)

    def export(self, commit=None, out=None, *extra):
        return self.run_cli("--repo", self.repo, "--commit", commit or self.sha,
                            "--manifest", "rules.json", "--out", out or self.out, *extra)

    def assert_rejected(self, result, out=None):
        self.assertNotEqual(result.returncode, 0, result.stdout)
        self.assertIn("export-source:", result.stderr)
        self.assertFalse((out or self.out).exists(), result.stderr)
        self.assertFalse(list(self.root.glob(".opensource-stage-*")))

    # Break caught: reading current worktree/HEAD instead of fixed Git blobs.
    def test_fixed_commit_ignores_dirty_staged_untracked_and_new_neighbors(self):
        self.put("src/hello.bin", b"HEAD content")
        self.put("src/neighbor.secret", b"must stay private")
        self.commit()
        self.put("src/hello.bin", b"staged secret")
        self.git("add", "src/hello.bin")
        self.put("src/hello.bin", b"unstaged secret")
        self.put("untracked.txt", b"untracked secret")
        self.rules(["private/history.txt"])
        result = self.export()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual((self.out / "src/hello.bin").read_bytes(), b"\x00hello\r\n\xff")
        files = {p.relative_to(self.out).as_posix() for p in self.out.rglob("*") if p.is_file()}
        self.assertEqual(files, {"src/hello.bin", "src/space \u4e2d\u6587.sh", METADATA})
        metadata = json.loads((self.out / METADATA).read_text(encoding="utf-8"))
        entry = next(e for e in metadata["files"] if e["path"] == "src/hello.bin")
        self.assertEqual(entry["sha256"], hashlib.sha256(b"\x00hello\r\n\xff").hexdigest())
        self.assertEqual(entry["size"], 9)
        self.assertEqual(metadata["rules"]["sha256"], hashlib.sha256(
            subprocess.check_output(["git", "-C", str(self.repo), "show", self.sha + ":rules.json"])).hexdigest())
        public_bytes = b"".join(p.read_bytes() for p in self.out.rglob("*") if p.is_file())
        self.assertNotIn(self.sha.encode(), public_bytes)
        self.assertNotIn(b"PRIVATE-HISTORY-SENTINEL", public_bytes)
        self.assertFalse((self.out / ".git").exists())

    # Break caught: accepting moving refs, non-commit objects, or abbreviated IDs.
    def test_only_complete_commit_object_is_accepted(self):
        for ref in ("HEAD", self.sha[:12], "f" * 40,
                    self.git("rev-parse", self.sha + "^{tree}"),
                    self.git("rev-parse", self.sha + ":rules.json")):
            with self.subTest(ref=ref):
                self.assert_rejected(self.export(commit=ref))

    # Break caught: trusting rules absent from requested commit.
    def test_missing_committed_manifest_is_rejected(self):
        self.git("rm", "rules.json")
        missing = self.commit()
        self.rules(["src/hello.bin"])
        self.assert_rejected(self.export(commit=missing))

    # Break caught: path expansion, traversal, unsafe Windows aliases and private paths.
    def test_unsafe_or_duplicate_paths_are_rejected_before_writing(self):
        cases = [["src/hello.bin"] * 2, ["src/hello.bin", "SRC/HELLO.BIN"],
                 ["../escape"], ["/absolute"], ["C:/escape"], ["src\\hello.bin"],
                 ["src//hello.bin"], ["src/./hello.bin"], ["src/*.bin"], ["src"],
                 ["src/CON.txt"], ["src/trailing."], ["src/file:stream"],
                 [".git/config"], ["private/history.txt"], ["docs/runbooks/deploy.md"],
                 ["ops/inventory/production.lock"], [METADATA]]
        for paths in cases:
            with self.subTest(paths=paths):
                self.rules(paths)
                self.assert_rejected(self.export(commit=self.commit()))

    # Break caught: symlinks, submodules, LFS pointers and absent approved files copied as content.
    def test_special_git_entries_missing_files_and_lfs_are_rejected(self):
        blob = self.git("hash-object", "-w", "--stdin", data=b"../secret")
        self.git("update-index", "--add", "--cacheinfo", "120000," + blob + ",link")
        self.git("update-index", "--add", "--cacheinfo", "160000," + self.sha + ",submodule")
        self.put("lfs.dat", b"version https://git-lfs.github.com/spec/v1\noid sha256:" + b"a" * 64 + b"\nsize 99\n")
        self.git("add", "lfs.dat")
        self.git("commit", "-qm", "special entries")
        for path in ("link", "submodule", "absent", "lfs.dat"):
            with self.subTest(path=path):
                self.rules([path])
                self.git("add", "rules.json")
                self.git("commit", "-qm", "rule")
                self.assert_rejected(self.export(commit=self.git("rev-parse", "HEAD")))

    # Break caught: export overwrites existing directory or exposes candidate inside source/.git.
    def test_existing_and_source_nested_destinations_are_rejected(self):
        for out in (self.out, self.repo / "public", self.repo / ".git" / "public"):
            with self.subTest(out=out):
                if out == self.out:
                    out.mkdir()
                    (out / "keep").write_bytes(b"keep")
                result = self.export(out=out)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("export-source:", result.stderr)
                if out == self.out:
                    self.assertEqual((out / "keep").read_bytes(), b"keep")
                else:
                    self.assertFalse(out.exists())

    # Break caught: metadata timestamps, private receipt leakage or destination mutation in verify.
    def test_deterministic_metadata_receipt_and_verify(self):
        receipt = self.root / "private-receipt.json"
        result = self.export(None, None, "--receipt", receipt)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(json.loads(receipt.read_text(encoding="utf-8"))["sourceCommit"], self.sha)
        self.assertFalse((self.out / receipt.name).exists())
        second = self.root / "public2"
        self.assertEqual(self.export(out=second).returncode, 0)
        self.assertEqual((self.out / METADATA).read_bytes(), (second / METADATA).read_bytes())
        self.assertEqual(self.run_cli("--verify", self.out).returncode, 0)
        metadata = json.loads((self.out / METADATA).read_text(encoding="utf-8"))
        script = next(e for e in metadata["files"] if e["path"].endswith(".sh"))
        self.assertEqual(script["mode"], "100755")

    # Break caught: verification silently accepts missing/extra/tampered files or modes.
    def test_verify_detects_drift(self):
        for drift in ("missing", "extra", "content", "directory", "mode", "metadata"):
            with self.subTest(drift=drift):
                out = self.root / drift
                self.assertEqual(self.export(out=out).returncode, 0)
                target = out / "src/hello.bin"
                if drift == "missing":
                    target.unlink()
                elif drift == "extra":
                    (out / "extra").write_bytes(b"unexpected")
                elif drift == "content":
                    target.write_bytes(b"changed")
                elif drift == "directory":
                    (out / "unapproved-empty-dir").mkdir()
                elif drift == "metadata":
                    value = json.loads((out / METADATA).read_text(encoding="utf-8"))
                    value["files"][0]["mode"] = "120000"
                    (out / METADATA).write_text(json.dumps(value), encoding="utf-8")
                elif os.name == "nt":
                    target.chmod(stat.S_IREAD)
                    self.addCleanup(target.chmod, stat.S_IWRITE)
                else:
                    target.chmod(0o755)
                result = self.run_cli("--verify", out)
                self.assertNotEqual(result.returncode, 0, result.stdout)
                self.assertIn("export-source:", result.stderr)

    # Break caught: receipt placed publicly or an existing receipt overwritten.
    def test_receipt_cannot_be_public_or_existing(self):
        self.assert_rejected(self.export(None, None, "--receipt", self.out / "receipt.json"))
        receipt = self.root / "receipt.json"
        receipt.write_text("keep")
        self.assert_rejected(self.export(None, None, "--receipt", receipt))
        self.assertEqual(receipt.read_text(), "keep")

    # Break caught: resolving --repo only as the supplied subdirectory permits source contamination.
    def test_repo_subdirectory_cannot_bypass_source_destination_guard(self):
        out = self.repo / "public"
        result = self.run_cli("--repo", self.repo / "src", "--commit", self.sha,
                              "--manifest", "rules.json", "--out", out)
        self.assert_rejected(result, out)

    # Break caught: paths that alias parent directories on Windows are emitted together.
    def test_case_colliding_parent_directories_are_rejected(self):
        spec = importlib.util.spec_from_file_location("export_under_test", SCRIPT)
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        with self.assertRaises(module.ExportError):
            module.checked_paths(["src/hello.bin", "SRC/second.bin"])
        # Git can store these paths even on a case-insensitive checkout.
        oid = self.git("rev-parse", self.sha + ":src/hello.bin")
        self.git("update-index", "--add", "--cacheinfo", "100644," + oid + ",SRC/second.bin")
        self.rules(["src/hello.bin", "SRC/second.bin"])
        self.git("add", "rules.json")
        self.git("commit", "-qm", "case aliased parents")
        self.assert_rejected(self.export(commit=self.git("rev-parse", "HEAD")))

    # Break caught: an interrupted final publish leaves staged source/receipt behind.
    def test_io_failure_cleans_stage_and_receipt_without_creating_output(self):
        spec = importlib.util.spec_from_file_location("export_under_test", SCRIPT)
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        receipt = self.root / "receipt.json"
        # Inject the actual I/O boundary failure after staging all bytes, then inspect disk.
        with mock.patch.object(module, "publish", side_effect=OSError("injected publish I/O failure")):
            with self.assertRaisesRegex(OSError, "injected publish"):
                module.export_source(self.repo, self.sha, "rules.json", self.out, receipt)
        self.assertFalse(self.out.exists())
        self.assertFalse(receipt.exists())
        self.assertFalse(list(self.root.glob(".opensource-stage-*")))

    # Break caught: Git replace refs can silently substitute a different reviewed commit.
    def test_git_replace_objects_cannot_change_committed_source(self):
        self.put("src/hello.bin", b"replacement-private-content")
        replacement = self.commit()
        self.git("replace", self.sha, replacement)
        result = self.export()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual((self.out / "src/hello.bin").read_bytes(), b"\x00hello\r\n\xff")

    # Break caught: a missing promisor blob invokes remote helpers and mutates source objects.
    def test_partial_clone_missing_blob_fails_without_invoking_remote(self):
        self.git("config", "uploadpack.allowFilter", "true")
        partial = self.root / "partial clone"
        result = subprocess.run(["git", "clone", "--filter=blob:none", "--no-checkout",
                                 "--no-local", self.repo.as_uri(), str(partial)],
                                stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        self.assertEqual(result.returncode, 0, result.stderr)
        config = subprocess.check_output(["git", "-C", str(partial), "config",
                                          "--get", "remote.origin.promisor"])
        self.assertEqual(config.strip(), b"true")
        # Materialize the committed rules only; the approved content must remain absent.
        subprocess.check_output(["git", "-C", str(partial), "show", self.sha + ":rules.json"])
        blob = self.git("rev-parse", self.sha + ":src/hello.bin")
        absent = subprocess.run(["git", "--no-lazy-fetch", "-C", str(partial),
                                 "cat-file", "-e", blob],
                                stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        self.assertNotEqual(absent.returncode, 0, "fixture unexpectedly hydrated source blob")
        marker = self.root / "remote-invoked"
        helper = self.root / "observe-upload-pack.py"
        helper.write_text("from pathlib import Path\n"
                          "Path(" + repr(str(marker)) + ").write_text('invoked')\n"
                          "raise SystemExit(1)\n", encoding="utf-8")
        # file:// transport executes this real upload-pack program if lazy fetch occurs.
        command = shlex.quote(Path(sys.executable).as_posix()) + " " + shlex.quote(helper.as_posix())
        subprocess.run(["git", "-C", str(partial), "config", "remote.origin.uploadpack", command],
                       check=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        before = {p.relative_to(partial / ".git/objects").as_posix(): p.read_bytes()
                  for p in (partial / ".git/objects").rglob("*") if p.is_file()}
        with mock.patch.dict(os.environ, {"GIT_NO_LAZY_FETCH": "1"}):
            result = self.run_cli("--repo", partial, "--commit", self.sha,
                                  "--manifest", "rules.json", "--out", self.out)
        self.assert_rejected(result)
        self.assertFalse(marker.exists(), "export invoked the configured promisor remote")
        after = {p.relative_to(partial / ".git/objects").as_posix(): p.read_bytes()
                 for p in (partial / ".git/objects").rglob("*") if p.is_file()}
        self.assertEqual(after, before, "export changed the source object store")

    # Break caught: the top-level directory is a Windows junction, bypassing link rejection.
    @unittest.skipUnless(os.name == "nt", "Windows junction contract")
    def test_verify_rejects_root_junction(self):
        self.assertEqual(self.export().returncode, 0)
        junction = self.root / "junction"
        result = subprocess.run(["cmd", "/c", "mklink", "/J", str(junction), str(self.out)],
                                stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.addCleanup(junction.rmdir)
        result = self.run_cli("--verify", junction)
        self.assertNotEqual(result.returncode, 0, result.stdout)
        self.assertIn("export-source:", result.stderr)


if __name__ == "__main__":
    unittest.main()
