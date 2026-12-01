"""Where DeepSeek Harness keeps its state, and how the image/Compose surface says so.

Three DSH facts make this worth its own guard, because each one is invisible until a container is
recreated or an operator is misled:

* DSH resolves its home from `$DSH_HOME` (default `~/.dsh`) and its shared agents root from
  `$DSH_AGENTS_HOME` (default `~/.agents`). In the image `$HOME` is `/var/lib/agentsmaster/cli-home`,
  which is inside the single writable `./data` mount -- so the profiles, storages and resumable
  sessions survive a recreated container only as long as nothing moves them out of that mount.
* The backend launches the CLI from `AGENTSMASTER_DSH_EXECUTABLE` (falling back to `dsh` on PATH).
  A Compose file that never passes the variable silently ignores an operator who sets it.
* A directory in `cli-home/.dsh` is not authentication: DSH answers the ACP handshake and
  `authenticate` with no key configured. Nothing in the image or the installer may write a
  credential file, and the documented instance file must stay the operator's own.

    python -B -m unittest discover -s ops/docker/install -p 'test_*.py'
"""

from __future__ import annotations

import re
import sys
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
DOCKER = HERE.parent
REPO = DOCKER.parents[1]
if str(HERE) not in sys.path:
    sys.path.insert(0, str(HERE))

import layout  # noqa: E402
import install_init  # noqa: E402
import verify_install  # noqa: E402

COMPOSE = (DOCKER / "compose.yaml").read_text(encoding="utf-8")
ENV_EXAMPLE = (DOCKER / ".env.example").read_text(encoding="utf-8")
DOCKERFILE = (DOCKER / "Dockerfile").read_text(encoding="utf-8")


def service_block(name):
    """The lines of one top-level compose service, up to the next service or section."""
    lines = COMPOSE.splitlines()
    start = next(index for index, line in enumerate(lines) if re.match(r"^  " + name + r":\s*$", line))
    block = []
    for line in lines[start + 1:]:
        if re.match(r"^  \S", line) or re.match(r"^[a-z][a-z-]*:", line):
            break
        block.append(line)
    return "\n".join(block)


class Layout(unittest.TestCase):
    def test_the_dsh_home_is_the_native_default_inside_the_data_volume(self):
        self.assertEqual(layout.CLI_HOME + "/.dsh", layout.DSH_HOME)
        self.assertEqual(layout.CLI_HOME + "/.agents", layout.DSH_AGENTS_HOME)

    def test_both_dsh_directories_are_inside_the_one_mounted_root(self):
        for directory in (layout.DSH_HOME, layout.DSH_AGENTS_HOME, layout.CLI_HOME):
            with self.subTest(directory=directory):
                self.assertTrue(directory.startswith(layout.DATA_ROOT + "/"), directory)

    def test_the_fixed_installer_directory_set_is_unchanged(self):
        """`.dsh` is created by the CLI like `.codex`; the recorded seven directories stay seven."""
        self.assertEqual(7, len(layout.DATA_DIRS))
        self.assertNotIn(layout.DSH_HOME, layout.DATA_DIRS)
        self.assertEqual(7, len(verify_install.DATA_DIRECTORIES))
        self.assertEqual(13, len(install_init.INSTALL_KEYS))


class ImageSurface(unittest.TestCase):
    def test_the_dsh_home_is_named_explicitly_next_to_home(self):
        self.assertIn("ENV HOME=" + layout.CLI_HOME, DOCKERFILE)
        self.assertIn("DSH_HOME=" + layout.DSH_HOME, DOCKERFILE)
        self.assertIn("DSH_AGENTS_HOME=" + layout.DSH_AGENTS_HOME, DOCKERFILE)

    def test_the_runtime_path_includes_the_installed_cli_launchers(self):
        self.assertIn("/opt/cli/node_modules/.bin", DOCKERFILE)

    def test_no_credential_file_is_created_or_copied(self):
        """The comment may name the operator's file; no instruction may create, copy or read it."""
        instructions = "\n".join(
            line for line in DOCKERFILE.splitlines()
            if line.strip() and not line.lstrip().startswith("#"))
        for name, text in (
                ("Dockerfile", instructions),
                ("install_init.py", Path(install_init.__file__).read_text(encoding="utf-8")),
                ("layout.py", Path(layout.__file__).read_text(encoding="utf-8"))):
            with self.subTest(name=name):
                self.assertNotIn(".credentials.yaml", text)
                self.assertNotIn("DEEPSEEK_API_KEY", text)


class ComposeWiring(unittest.TestCase):
    def test_the_app_passes_the_dsh_executable_override(self):
        app = service_block("app")
        self.assertIn("AGENTSMASTER_DSH_EXECUTABLE:", app)
        self.assertIn("${AGENTSMASTER_DSH_EXECUTABLE:-}", app)

    def test_the_app_mounts_the_data_root_that_holds_the_dsh_home(self):
        self.assertIn("./data:" + layout.DATA_ROOT, service_block("app"))

    def test_the_example_documents_the_override_the_state_root_and_the_absence_of_credentials(self):
        self.assertIn("AGENTSMASTER_DSH_EXECUTABLE", ENV_EXAMPLE)
        self.assertIn("cli-home/.dsh", ENV_EXAMPLE)
        self.assertIn("does NOT mean the account is authenticated", ENV_EXAMPLE)
        self.assertNotIn("DEEPSEEK_API_KEY=", ENV_EXAMPLE)


if __name__ == "__main__":
    unittest.main()
