"""Tests for the image inventory and licence-material check."""

from __future__ import annotations

import json
import sys
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
if str(HERE) not in sys.path:
    sys.path.insert(0, str(HERE))

import sbom  # noqa: E402

DPKG = (
    "ca-certificates\t20230311ubuntu0.24.04.1\tca-certificates\n"
    "git\t1:2.43.0-1ubuntu7.2\tgit\n"
    "python3\t3.12.3-0ubuntu2\tpython3-defaults\n"
)
JARS = (
    "BOOT-INF/lib/spring-core-7.0.1.jar\n"
    "BOOT-INF/lib/jackson-databind-3.0.2.jar\n"
    "BOOT-INF/lib/notices.txt\n"
)
LOCK = json.dumps({
    "packages": {
        "": {"name": "agentsmaster-cli", "version": "0.0.0"},
        "node_modules/@openai/codex": {"version": "0.162.1", "resolved": "file:codex.tgz"},
        "node_modules/@openai/codex-linux-x64": {"version": "0.162.1-linux-x64",
                                                "resolved": "https://registry.npmjs.org/x.tgz"},
        "node_modules/@tencent-ai/codebuddy-code": {"version": "2.164.0", "license": "MIT"},
        "node_modules/@deepseek-ai/dsh": {"version": "0.2.1-rc.5", "license": "MIT"},
        "node_modules/@deepseek-ai/dsh-acp": {"version": "0.2.1-rc.5", "license": "MIT"},
        "node_modules/@agentclientprotocol/sdk": {"version": "1.4.0", "license": "Apache-2.0"},
    }
})
LICENCE = "MIT License\n\nCopyright (c) 2026 synthetic fixture holder\n"


class FakeImage:
    def __init__(self, notices=sbom.REQUIRED_NOTICES, dpkg=DPKG, jars=JARS, lock=LOCK, licences=None):
        self.notices = notices
        self.dpkg = dpkg
        self.jars = jars
        self.lock = lock
        self.licences = (licences if licences is not None
                         else {path: LICENCE for path in sbom.REQUIRED_CLI_LICENSES})
        self.calls = []

    def __call__(self, image, argv):
        self.calls.append(list(argv))
        if argv[0] == "dpkg-query":
            return self.dpkg
        if argv[0] == "python3":
            return self.jars
        if argv[0] == "cat":
            if argv[1].endswith("package-lock.json"):
                return self.lock
            if argv[1] in self.licences:
                return self.licences[argv[1]]
            raise sbom.Rejected("image command failed: cat " + argv[1])
        if argv[0] == "ls":
            return "\n".join(self.notices) + "\n"
        raise AssertionError("unexpected command " + argv[0])


class Collect(unittest.TestCase):
    def setUp(self):
        self.scratch = tempfile.TemporaryDirectory()
        self.out = Path(self.scratch.name) / "out"

    def tearDown(self):
        self.scratch.cleanup()

    def test_inventory_covers_os_jars_and_npm(self):
        body, path = sbom.collect("agentsmaster:test", self.out, run=FakeImage())
        self.assertTrue(path.is_file())
        self.assertEqual(body["components"]["os"]["git"]["version"], "1:2.43.0-1ubuntu7.2")
        self.assertIn("BOOT-INF/lib/spring-core-7.0.1.jar", body["components"]["jars"])
        self.assertEqual(body["components"]["jars"]["BOOT-INF/lib/spring-core-7.0.1.jar"]["artifact"],
                         "spring-core")
        self.assertEqual(body["components"]["npm"]["@openai/codex-linux-x64"]["version"],
                         "0.162.1-linux-x64")

    def test_checksums_are_written_next_to_the_sbom(self):
        sbom.collect("agentsmaster:test", self.out, run=FakeImage())
        listing = (self.out / "SHA256SUMS").read_text(encoding="ascii")
        self.assertIn("sbom.json", listing)

    def test_missing_licence_material_is_a_refusal_not_a_gap(self):
        with self.assertRaises(sbom.Rejected) as refused:
            sbom.collect("agentsmaster:test", self.out,
                         run=FakeImage(notices=("LICENSE", "NOTICE", "THIRD_PARTY_NOTICES.md")))
        self.assertIn("ratatui-LICENSE", str(refused.exception))

    def test_an_image_without_os_packages_is_refused(self):
        with self.assertRaises(sbom.Rejected):
            sbom.collect("agentsmaster:test", self.out, run=FakeImage(dpkg=""))

    def test_the_inventory_names_the_harness_the_console_drives(self):
        body, _ = sbom.collect("agentsmaster:test", self.out, run=FakeImage())
        for name in sbom.REQUIRED_CLI_PACKAGES:
            with self.subTest(name=name):
                self.assertIn(name, body["components"]["npm"])
        self.assertEqual(sorted(sbom.REQUIRED_CLI_LICENSES), body["notices"]["cli_licenses"])

    def test_a_missing_cli_licence_text_is_a_refusal(self):
        licences = {path: LICENCE for path in sbom.REQUIRED_CLI_LICENSES[:-1]}
        with self.assertRaises(sbom.Rejected) as refused:
            sbom.collect("agentsmaster:test", self.out, run=FakeImage(licences=licences))
        self.assertIn("CLI licence text is missing", str(refused.exception))

    def test_an_empty_cli_licence_text_is_a_refusal(self):
        licences = {path: "\n" for path in sbom.REQUIRED_CLI_LICENSES}
        with self.assertRaises(sbom.Rejected) as refused:
            sbom.collect("agentsmaster:test", self.out, run=FakeImage(licences=licences))
        self.assertIn("empty", str(refused.exception))

    def test_an_inventory_without_the_harness_packages_is_a_refusal(self):
        lock = json.loads(LOCK)
        del lock["packages"]["node_modules/@deepseek-ai/dsh-acp"]
        with self.assertRaises(sbom.Rejected) as refused:
            sbom.collect("agentsmaster:test", self.out, run=FakeImage(lock=json.dumps(lock)))
        self.assertIn("launched package", str(refused.exception))

    def test_an_image_without_bundled_jars_is_refused(self):
        with self.assertRaises(sbom.Rejected):
            sbom.collect("agentsmaster:test", self.out, run=FakeImage(jars=""))

    def test_the_jar_listing_runs_on_the_interpreter_the_image_ships(self):
        # The release image has python3 and no unzip; an inventory that needs unzip can never
        # describe the bytes that were actually shipped.
        image = FakeImage()
        sbom.collect("agentsmaster:test", self.out, run=image)
        listing = [call for call in image.calls if call[0] == "python3"]
        self.assertEqual(len(listing), 1)
        self.assertIn(sbom.APP_JAR, listing[0])
        self.assertNotIn("unzip", " ".join(" ".join(call) for call in image.calls))


class Verify(unittest.TestCase):
    def setUp(self):
        self.scratch = tempfile.TemporaryDirectory()
        self.out = Path(self.scratch.name) / "out"
        self.path = sbom.collect("agentsmaster:test", self.out, run=FakeImage())[1]

    def tearDown(self):
        self.scratch.cleanup()

    def test_a_complete_sbom_verifies(self):
        self.assertEqual(sbom.verify(self.path)["image"], "agentsmaster:test")

    def test_a_sbom_whose_notice_is_gone_is_refused(self):
        body = json.loads(self.path.read_text(encoding="utf-8"))
        body["notices"]["present"] = ["LICENSE", "NOTICE", "THIRD_PARTY_NOTICES.md"]
        self.path.write_text(json.dumps(body), encoding="utf-8")
        with self.assertRaises(sbom.Rejected):
            sbom.verify(self.path)

    def test_a_sbom_whose_cli_licence_record_is_gone_is_refused(self):
        body = json.loads(self.path.read_text(encoding="utf-8"))
        body["notices"]["cli_licenses"] = body["notices"]["cli_licenses"][:-1]
        self.path.write_text(json.dumps(body), encoding="utf-8")
        with self.assertRaises(sbom.Rejected) as refused:
            sbom.verify(self.path)
        self.assertIn("CLI licence text", str(refused.exception))

    def test_an_empty_section_is_refused(self):
        body = json.loads(self.path.read_text(encoding="utf-8"))
        body["components"]["npm"] = {}
        self.path.write_text(json.dumps(body), encoding="utf-8")
        with self.assertRaises(sbom.Rejected):
            sbom.verify(self.path)


class Parsing(unittest.TestCase):
    def test_jar_versions_are_split_from_artifacts(self):
        parsed = sbom.parse_jars(JARS)
        self.assertEqual(parsed["BOOT-INF/lib/jackson-databind-3.0.2.jar"]["version"], "3.0.2")

    def test_dpkg_keeps_the_source_package(self):
        parsed = sbom.parse_dpkg("python3\t3.12.3\tpython3-defaults\n")
        self.assertEqual(parsed["python3"]["source"], "python3-defaults")


if __name__ == "__main__":
    unittest.main()
