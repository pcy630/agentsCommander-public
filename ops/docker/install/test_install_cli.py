"""Tests for the build-time CLI installer.

The failure this covers is not hypothetical: installing the platform tarball next to the meta
package makes npm treat both as `@openai/codex`, so the launcher is overwritten by the
version that has no launcher, and the image ends up with no `codex` on PATH at all.
"""

from __future__ import annotations

import contextlib
import io
import json
import os
import sys
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
if str(HERE) not in sys.path:
    sys.path.insert(0, str(HERE))

import install_cli  # noqa: E402

PINS = json.loads((HERE.parents[0] / "probe" / "cli_compat" / "pins.json").read_text(encoding="utf-8"))
DSH = [entry for entry in PINS if entry["package"] == "@deepseek-ai/dsh"]


class DshPin(unittest.TestCase):
    """The third CLI is pinned by the fixed rc.5 release, not by the `latest` dist-tag."""

    def test_the_fixed_release_is_the_only_dsh_pin(self):
        self.assertEqual(1, len(DSH), "exactly one DSH pin is allowed")
        pin = DSH[0]
        self.assertEqual("0.2.1-rc.5", pin["version"])
        self.assertEqual("https://registry.npmjs.org/@deepseek-ai/dsh/-/dsh-0.2.1-rc.5.tgz", pin["url"])
        self.assertEqual("60987566f19e0ded1f7918c00a65c19c56ea25f5977ee0bfd5697c5c113ec4e1", pin["sha256"])
        self.assertEqual("sha512-WkyJZv4zl9sCAxSzRctGm58m0rilGqwR6pniBiLOz5CPDfHfDuAUicg0AAazXI7oj/"
                         "Cph6/cjNTncA/rpLTXpw==", pin["integrity"])
        self.assertTrue(pin["integrity_verified"])
        self.assertFalse(install_cli.is_platform_build(pin), "dsh ships one package, not a platform build")

    def test_the_real_binary_name_is_declared(self):
        self.assertEqual(["dsh"], DSH[0]["binaries"])

    def test_the_two_existing_clis_keep_their_binaries(self):
        binaries = {entry["package"]: entry.get("binaries") for entry in PINS if not install_cli.is_platform_build(entry)}
        self.assertEqual(["codex"], binaries["@openai/codex"])
        self.assertEqual(["codebuddy"], binaries["@tencent-ai/codebuddy-code"])

    def test_the_version_probe_is_the_pinned_cli_version(self):
        probe = DSH[0]["version_probe"]
        self.assertEqual(["--version"], probe["args"])
        self.assertEqual("0.2.1-rc.5", probe["stdout"])

    def test_the_dependency_closure_is_evidence_beyond_the_top_tarball(self):
        closure = DSH[0]["closure"]
        self.assertEqual("@deepseek-ai/dsh", closure["scopedPrefix"])
        self.assertEqual("0.2.1-rc.5", closure["scopedVersion"])
        required = {item["name"]: item for item in closure["required"]}
        self.assertEqual("0.2.1-rc.5", required["@deepseek-ai/dsh-acp"]["version"])
        self.assertEqual("1.4.0", required["@agentclientprotocol/sdk"]["version"])
        for name in required:
            self.assertTrue(required[name]["integrity"].startswith("sha512-"), name)
        ranged = {item["name"]: item for item in closure["ranged"]}
        # The framework packages and open ranges the published manifest leaves unpinned, each fixed to
        # the resolution observed for this pin.
        self.assertEqual({"@deepseek-ai/cordis", "@deepseek-ai/cordis-plugin-group",
                          "@deepseek-ai/cordis-plugin-include", "@deepseek-ai/cordis-plugin-loader",
                          "@deepseek-ai/cordis-plugin-timer", "@deepseek-ai/cosmokit",
                          "@deepseek-ai/schemastery", "@deepseek-ai/node-addon-system",
                          "commander", "js-yaml", "node-addon-require-builtin"}, set(ranged))
        for name in ranged:
            self.assertTrue(ranged[name]["version"].strip(), name)
            self.assertTrue(ranged[name]["integrity"].startswith("sha512-"), name)


class Binaries(unittest.TestCase):
    def setUp(self):
        self.scratch = tempfile.TemporaryDirectory()
        self.addCleanup(self.scratch.cleanup)
        self.prefix = Path(self.scratch.name)
        (self.prefix / "node_modules" / ".bin").mkdir(parents=True)

    def link(self, name):
        target = self.prefix / "node_modules" / ".bin" / name
        target.write_text("#!/usr/bin/env node\n", encoding="utf-8")

    def test_the_declared_binaries_must_all_exist(self):
        for name in install_cli.expected_binaries(PINS):
            self.link(name)
        install_cli.verify_binaries(self.prefix, install_cli.expected_binaries(PINS))

    def test_a_missing_dsh_binary_is_a_refusal(self):
        for name in install_cli.expected_binaries(PINS):
            if name != "dsh":
                self.link(name)
        with self.assertRaises(SystemExit):
            install_cli.verify_binaries(self.prefix, install_cli.expected_binaries(PINS))

    def test_a_pin_without_a_declared_binary_is_a_configuration_error(self):
        with self.assertRaises(SystemExit):
            install_cli.expected_binaries([{"package": "x", "version": "1.0.0"}])


class InstallCommand(unittest.TestCase):
    """The install step keeps --ignore-scripts and then checks what it declared it installed."""

    def setUp(self):
        self.scratch = tempfile.TemporaryDirectory()
        self.addCleanup(self.scratch.cleanup)
        self.prefix = Path(self.scratch.name) / "cli"
        self.calls = []

    def runner(self, returncode=0):
        def run(command, **kwargs):
            self.calls.append((list(command), kwargs))
            return type("Completed", (), {"returncode": returncode})()
        return run

    def test_the_command_is_the_ignore_scripts_tarball_install(self):
        install_cli.install(self.prefix, [Path("a.tgz")], "/fake/npm", binaries=(),
                            runner=self.runner())
        command, _ = self.calls[0]
        self.assertEqual(["/fake/npm", "install", "--ignore-scripts", "--no-audit", "--no-fund",
                          "a.tgz"], command)

    def test_a_failed_npm_install_is_a_refusal(self):
        with self.assertRaises(SystemExit):
            install_cli.install(self.prefix, [Path("a.tgz")], "/fake/npm", binaries=(),
                                runner=self.runner(returncode=1))

    def test_the_installed_binaries_are_checked(self):
        with self.assertRaises(SystemExit):
            install_cli.install(self.prefix, [Path("a.tgz")], "/fake/npm", binaries=("dsh",),
                                runner=self.runner())


class PinnedResolution(unittest.TestCase):
    """The top tarball's hash is not the dependency closure: the resolved tree is checked too."""

    def setUp(self):
        self.scratch = tempfile.TemporaryDirectory()
        self.addCleanup(self.scratch.cleanup)
        self.prefix = Path(self.scratch.name)

    def lock(self, packages):
        (self.prefix / "package-lock.json").write_text(json.dumps({"packages": packages}), encoding="utf-8")

    def installed(self):
        """A lock that matches every pin, derived from the pins themselves."""
        packages = {}
        for entry in PINS:
            if install_cli.is_platform_build(entry):
                continue
            packages["node_modules/" + entry["package"]] = {"version": entry["version"],
                                                            "integrity": entry["integrity"]}
        return packages

    def closure(self, packages):
        entry = DSH[0]
        for item in entry["closure"]["required"] + entry["closure"]["ranged"]:
            packages["node_modules/" + item["name"]] = {"version": item["version"],
                                                         "integrity": item["integrity"]}
        # One ordinary scoped sibling, so the scoped-version rule has something to check.
        packages["node_modules/@deepseek-ai/dsh-base"] = {"version": entry["closure"]["scopedVersion"],
                                                         "integrity": "sha512-BASE"}
        return packages

    def test_a_matching_pinned_tree_passes(self):
        self.lock(self.closure(self.installed()))
        install_cli.verify_pinned_resolution(self.prefix, PINS)
        install_cli.verify_closure(self.prefix, PINS)

    def test_a_drifted_top_package_version_is_a_refusal(self):
        packages = self.closure(self.installed())
        packages["node_modules/@deepseek-ai/dsh"]["version"] = "0.2.2"
        self.lock(packages)
        with self.assertRaises(SystemExit):
            install_cli.verify_pinned_resolution(self.prefix, PINS)

    def test_a_drifted_top_package_integrity_is_a_refusal(self):
        packages = self.closure(self.installed())
        packages["node_modules/@tencent-ai/codebuddy-code"]["integrity"] = "sha512-AAAA"
        self.lock(packages)
        with self.assertRaises(SystemExit):
            install_cli.verify_pinned_resolution(self.prefix, PINS)

    def test_a_missing_top_package_is_a_refusal(self):
        packages = self.closure(self.installed())
        del packages["node_modules/@deepseek-ai/dsh"]
        self.lock(packages)
        with self.assertRaises(SystemExit):
            install_cli.verify_pinned_resolution(self.prefix, PINS)

    def test_a_drifted_scoped_dependency_is_a_refusal(self):
        packages = self.closure(self.installed())
        packages["node_modules/@deepseek-ai/dsh-base"]["version"] = "0.2.0-rc.2"
        self.lock(packages)
        with self.assertRaises(SystemExit):
            install_cli.verify_closure(self.prefix, PINS)

    def test_a_missing_acp_chain_is_a_refusal(self):
        packages = self.closure(self.installed())
        del packages["node_modules/@deepseek-ai/dsh-acp"]
        self.lock(packages)
        with self.assertRaises(SystemExit):
            install_cli.verify_closure(self.prefix, PINS)

    def test_a_drifted_acp_sdk_is_a_refusal(self):
        packages = self.closure(self.installed())
        packages["node_modules/@agentclientprotocol/sdk"]["version"] = "1.5.0"
        self.lock(packages)
        with self.assertRaises(SystemExit):
            install_cli.verify_closure(self.prefix, PINS)

    def test_a_drifted_open_range_is_a_refusal(self):
        packages = self.closure(self.installed())
        packages["node_modules/commander"]["version"] = "16.0.0"
        self.lock(packages)
        with self.assertRaises(SystemExit):
            install_cli.verify_closure(self.prefix, PINS)

    def test_a_package_from_an_unapproved_source_is_a_refusal(self):
        packages = self.closure(self.installed())
        packages["node_modules/left-pad"] = {"version": "1.0.0", "integrity": "sha512-AAAA",
                                             "resolved": "https://example.com/left-pad.tgz"}
        self.lock(packages)
        with self.assertRaises(SystemExit):
            install_cli.verify_closure(self.prefix, PINS)

    def test_the_installers_own_tarballs_are_accepted(self):
        packages = self.closure(self.installed())
        for entry in PINS:
            if install_cli.is_platform_build(entry):
                continue
            resolved = packages["node_modules/" + entry["package"]]
            resolved["resolved"] = "file:../../../tmp/build/%s" % entry["file"]
        self.lock(packages)
        install_cli.verify_closure(self.prefix, PINS)

    def test_a_transitive_local_tarball_is_a_refusal(self):
        packages = self.closure(self.installed())
        packages["node_modules/left-pad"] = {"version": "1.0.0", "integrity": "sha512-AAAA",
                                             "resolved": "file:../../tmp/build/left-pad.tgz"}
        self.lock(packages)
        errors = io.StringIO()
        with contextlib.redirect_stderr(errors), self.assertRaises(SystemExit):
            install_cli.verify_closure(self.prefix, PINS)
        self.assertIn("local artifact outside the pinned install set", errors.getvalue())

    def test_a_top_level_tarball_that_is_not_the_pinned_one_is_a_refusal(self):
        cases = {
            "wrong file": ("file:../../tmp/build/other.tgz", None, None),
            "wrong version": ("file:../../tmp/build/dsh.tgz", "0.2.2", None),
            "wrong integrity": ("file:../../tmp/build/dsh.tgz", None, "sha512-AAAA"),
        }
        for label, (source, version, integrity) in cases.items():
            with self.subTest(label):
                packages = self.closure(self.installed())
                entry = packages["node_modules/@deepseek-ai/dsh"]
                entry["resolved"] = source
                if version:
                    entry["version"] = version
                if integrity:
                    entry["integrity"] = integrity
                self.lock(packages)
                with self.assertRaises(SystemExit):
                    install_cli.verify_closure(self.prefix, PINS)

    def test_a_missing_lock_file_is_a_refusal(self):
        with self.assertRaises(SystemExit):
            install_cli.verify_pinned_resolution(self.prefix, PINS)


class VersionProbe(unittest.TestCase):
    """The pinned version is matched exactly, not found inside a longer string.

    `0.2.1-rc.50` and `0.2.1-rc.5\n0.2.1-rc.4` both contain `0.2.1-rc.5`, so a substring check cannot
    tell the pinned release from a later one or from mixed output.
    """

    def setUp(self):
        self.probe = DSH[0]["version_probe"]

    def test_the_pinned_output_passes(self):
        install_cli.check_version_output(self.probe, 0, "0.2.1-rc.5\n", "")
        install_cli.check_version_output(self.probe, 0, "0.2.1-rc.5", "")

    def test_a_longer_version_sharing_the_prefix_is_a_refusal(self):
        for stdout in ("0.2.1-rc.50\n", "0.2.1-rc.5.1\n", "10.2.1-rc.5\n"):
            with self.subTest(stdout=stdout):
                with self.assertRaises(SystemExit):
                    install_cli.check_version_output(self.probe, 0, stdout, "")

    def test_mixed_or_multi_line_output_is_a_refusal(self):
        for stdout in ("warning: something\n0.2.1-rc.5\n", "0.2.1-rc.5\n0.2.1-rc.4\n",
                       "0.2.1-rc.5 extra", ""):
            with self.subTest(stdout=stdout):
                with self.assertRaises(SystemExit):
                    install_cli.check_version_output(self.probe, 0, stdout, "")

    def test_noise_on_stderr_or_a_nonzero_exit_is_a_refusal(self):
        with self.assertRaises(SystemExit):
            install_cli.check_version_output(self.probe, 0, "0.2.1-rc.5\n", "ExperimentalWarning\n")
        with self.assertRaises(SystemExit):
            install_cli.check_version_output(self.probe, 2, "0.2.1-rc.5\n", "")

    def test_the_probe_declares_the_exact_stdout(self):
        self.assertEqual("0.2.1-rc.5", self.probe["stdout"])
        self.assertNotIn("contains", self.probe)

    @unittest.skipUnless(os.name == "posix", "the shebang shim npm writes only runs on POSIX")
    def test_the_posix_probe_runs_the_named_binary_only(self):
        scratch = tempfile.TemporaryDirectory()
        self.addCleanup(scratch.cleanup)
        prefix = Path(scratch.name)
        (prefix / "node_modules" / ".bin").mkdir(parents=True)
        launcher = prefix / "node_modules" / ".bin" / "dsh"
        launcher.write_text("#!/bin/sh\necho 0.2.1-rc.5\n", encoding="utf-8")
        launcher.chmod(0o755)
        install_cli.verify_version(prefix, [DSH[0]])

    @unittest.skipUnless(os.name == "posix", "the shebang shim npm writes only runs on POSIX")
    def test_the_posix_probe_refuses_a_launcher_that_reports_a_later_release(self):
        scratch = tempfile.TemporaryDirectory()
        self.addCleanup(scratch.cleanup)
        prefix = Path(scratch.name)
        (prefix / "node_modules" / ".bin").mkdir(parents=True)
        launcher = prefix / "node_modules" / ".bin" / "dsh"
        launcher.write_text("#!/bin/sh\necho 0.2.1-rc.50\n", encoding="utf-8")
        launcher.chmod(0o755)
        with self.assertRaises(SystemExit):
            install_cli.verify_version(prefix, [DSH[0]])


class Classification(unittest.TestCase):
    def test_the_meta_package_is_installed(self):
        meta = [entry for entry in PINS if entry["version"] == "0.162.1"]
        self.assertEqual(len(meta), 1)
        self.assertFalse(install_cli.is_platform_build(meta[0]))

    def test_the_platform_build_is_not_installed(self):
        native = [entry for entry in PINS if entry["version"] == "0.162.1-linux-x64"]
        self.assertEqual(len(native), 1)
        self.assertTrue(install_cli.is_platform_build(native[0]))

    def test_the_codebuddy_package_is_installed(self):
        codebuddy = [entry for entry in PINS if entry["package"] == "@tencent-ai/codebuddy-code"]
        self.assertFalse(install_cli.is_platform_build(codebuddy[0]))


class PlatformResolution(unittest.TestCase):
    def setUp(self):
        self.scratch = tempfile.TemporaryDirectory()
        self.prefix = Path(self.scratch.name)

    def tearDown(self):
        self.scratch.cleanup()

    def lock(self, packages):
        (self.prefix / "package-lock.json").write_text(json.dumps({"packages": packages}), encoding="utf-8")

    def test_a_matching_resolution_passes(self):
        native = [entry for entry in PINS if entry["version"] == "0.162.1-linux-x64"][0]
        self.lock({"node_modules/@openai/codex": {"version": "0.162.1"},
                   "node_modules/@openai/codex-linux-x64": {"version": native["version"],
                                                          "integrity": native["integrity"]}})
        install_cli.verify_platform_resolution(self.prefix, PINS)

    def test_a_drifted_version_is_a_refusal(self):
        native = [entry for entry in PINS if entry["version"] == "0.162.1-linux-x64"][0]
        self.lock({"node_modules/@openai/codex-linux-x64": {"version": "0.163.0",
                                                           "integrity": native["integrity"]}})
        with self.assertRaises(SystemExit):
            install_cli.verify_platform_resolution(self.prefix, PINS)

    def test_a_drifted_integrity_is_a_refusal(self):
        native = [entry for entry in PINS if entry["version"] == "0.162.1-linux-x64"][0]
        self.lock({"node_modules/@openai/codex-linux-x64": {"version": native["version"],
                                                           "integrity": "sha512-AAAA"}})
        with self.assertRaises(SystemExit):
            install_cli.verify_platform_resolution(self.prefix, PINS)

    def test_a_missing_platform_package_is_a_refusal(self):
        self.lock({"node_modules/@openai/codex": {"version": "0.162.1"}})
        with self.assertRaises(SystemExit):
            install_cli.verify_platform_resolution(self.prefix, PINS)

    def test_a_missing_lock_file_is_a_refusal(self):
        with self.assertRaises(SystemExit):
            install_cli.verify_platform_resolution(self.prefix, PINS)


if __name__ == "__main__":
    unittest.main()
