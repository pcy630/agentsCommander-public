"""Guards what the distributed image does *not* carry into a customer's host.

The applied image used to copy the npm CLI into the runtime layer together with the two agent
CLIs. Nothing in the product calls npm: ``install_cli.py`` verifies and installs the pinned
tarballs at build time and the CLIs are started through ``node``. The copy therefore shipped
npm's own bundled dependency tree -- 1 CRITICAL and 13 HIGH findings on the 2026-10-28 scan --
none of which the product can execute.

These assertions read the Dockerfile as text. That is deliberate: they cost nothing, they run on
any machine, and they are the only check that notices someone copying the tree back in a build
that would otherwise succeed.
"""

from __future__ import annotations

import re
import unittest
from pathlib import Path

DOCKERFILE = Path(__file__).resolve().parent / "Dockerfile"
FROM = re.compile(r"^FROM\s+(?P<base>\S+)(?:\s+AS\s+(?P<name>\S+))?\s*$", re.IGNORECASE)
NODE_BASE = "${BASE_NODE}"


def _stages(text):
    """Split the Dockerfile into stages, dropping comment lines.

    A comment that mentions a path is documentation, not a copy: the earlier version of this file
    counted a comment as a hit and read the CLI installer into the backend stage.
    """
    stages = []
    current = None
    for line in text.splitlines():
        stripped = line.strip()
        if not stripped or stripped.startswith("#"):
            continue
        match = FROM.match(stripped)
        if match:
            current = {"base": match.group("base"), "name": match.group("name") or "", "lines": []}
            stages.append(current)
            continue
        if current is not None:
            current["lines"].append(stripped)
    return stages


class DockerfileLayers(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.text = DOCKERFILE.read_text(encoding="utf-8")
        cls.stages = _stages(cls.text)
        cls.by_name = {stage["name"]: stage for stage in cls.stages if stage["name"]}

    def runtime(self):
        self.assertIn("runtime", self.by_name, "the last stage must stay the applied image")
        return self.by_name["runtime"]

    def copies(self, stage, fragment):
        return [
            line.strip()
            for line in stage["lines"]
            if line.strip().upper().startswith("COPY") and fragment in line
        ]

    def test_the_runtime_stage_does_not_carry_the_npm_cli_tree(self):
        shipped = [line for line in self.runtime()["lines"] if "node_modules/npm" in line]
        self.assertEqual([], shipped, "npm's bundled dependency tree is shipped to every host")

    def test_the_runtime_stage_does_not_link_npm_or_npx(self):
        linked = [
            line
            for line in self.runtime()["lines"]
            if "npm-cli.js" in line or "npx-cli.js" in line
        ]
        self.assertEqual([], linked, "a link without the tree is dead, and the tree is refused above")

    def test_the_agent_clis_are_installed_outside_the_runtime_stage(self):
        installer = [
            stage["name"]
            for stage in self.stages
            if any("install_cli.py" in line for line in stage["lines"])
        ]
        self.assertEqual(1, len(installer), "the CLI installer must run in exactly one build stage")
        self.assertNotEqual("runtime", installer[0], "installing the CLIs needs npm in that stage")

    def test_the_clis_are_installed_against_the_node_that_runs_them(self):
        installer = next(
            stage
            for stage in self.stages
            if any("install_cli.py" in line for line in stage["lines"])
        )
        self.assertEqual(
            NODE_BASE,
            installer["base"],
            "native optional packages are built for the base node; a different node may not load them",
        )
        self.assertTrue(
            self.copies(installer, "pins.json"),
            "the installer reads the same verified pins the compatibility probe uses",
        )

    def test_the_installer_stage_provides_the_downloader_the_installer_calls(self):
        """install_cli.py shells out to curl; the first build in a fresh `cli` stage failed on it.

        The tool used to live in the runtime stage, so moving the install without moving the
        downloader is a mistake that only a real build notices -- unless this line notices first.
        """
        installer = next(
            stage
            for stage in self.stages
            if any("install_cli.py" in line for line in stage["lines"])
        )
        self.assertIn(
            "curl",
            "\n".join(installer["lines"]),
            "install_cli.py downloads with curl, so the stage that runs it has to install curl",
        )

    def test_the_runtime_stage_takes_only_the_installed_cli_tree(self):
        installer = next(
            stage
            for stage in self.stages
            if any("install_cli.py" in line for line in stage["lines"])
        )
        copied = self.copies(self.runtime(), "/opt/cli")
        self.assertEqual(
            [f"COPY --from={installer['name']} /opt/cli /opt/cli"],
            copied,
            "the runtime must take the installed CLIs from the installer stage and nowhere else",
        )

    def test_the_runtime_stage_takes_node_from_the_same_base(self):
        copied = self.copies(self.runtime(), "/usr/local/bin/node")
        self.assertEqual(1, len(copied), "the runtime needs node, and needs exactly one of it")
        source = re.search(r"--from=(\S+)", copied[0]).group(1)
        self.assertEqual(
            NODE_BASE,
            self.by_name[source]["base"],
            "the node that runs the CLIs must be the node they were installed against",
        )


if __name__ == "__main__":
    unittest.main()
