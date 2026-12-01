"""Exercise the image names shipped to operators and used by release preparation.

The workflow shell runs with a recording Docker stand-in; no Docker daemon is needed.
The package is assembled by the real packager, including its Compose and gateway files.
"""

from __future__ import annotations

import json
import os
import re
import subprocess
import sys
import tempfile
import textwrap
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
if str(HERE) not in sys.path:
    sys.path.insert(0, str(HERE))
import package_installer  # noqa: E402


def mapping(lines, key, indent):
    """Select one YAML mapping by its indentation, without a YAML dependency."""
    start = next(i for i, line in enumerate(lines)
                 if re.fullmatch(r" " * indent + re.escape(key) + r":(?:\s+&\w+)?\s*", line))
    result = []
    for line in lines[start + 1:]:
        if line.strip() and not line.lstrip().startswith("#"):
            if len(line) - len(line.lstrip()) <= indent:
                break
        result.append(line)
    return result


def value(lines, key, indent):
    pattern = re.compile(r" " * indent + re.escape(key) + r":\s*(\S+)\s*$")
    values = [match.group(1) for line in lines if (match := pattern.fullmatch(line))]
    if len(values) != 1:
        raise AssertionError(f"expected one {key} at indentation {indent}, found {values}")
    return values[0]


def resolve(expression, environment):
    """Resolve the Compose default-value form used by these image references."""
    match = re.fullmatch(r"\$\{([A-Z_]+):-([^}]+)\}", expression)
    if not match:
        raise AssertionError(f"expected a Compose image override with a default: {expression}")
    return environment.get(match.group(1)) or match.group(2)


def workflow_script(name):
    lines = (ROOT / ".github/workflows/docker-release.yml").read_text(encoding="utf-8").splitlines()
    start = lines.index("      - name: " + name)
    while lines[start] != "        run: |":
        start += 1
    body = []
    for line in lines[start + 1:]:
        if line and not line.startswith("          "):
            break
        body.append(line[10:] if line else "")
    return "\n".join(body) + "\n"


class PackagedImageDefaults(unittest.TestCase):
    def setUp(self):
        scratch = tempfile.TemporaryDirectory()
        self.addCleanup(scratch.cleanup)
        self.package, _ = package_installer.build(ROOT, scratch.name, "1.2.3", "agentscommander:1.2.3")

    def test_environment_template_selects_the_product_images(self):
        result = subprocess.run(
            ["bash", "-c", 'set -a; . "$1"; printf "%s\\n%s\\n" "$AGENTSMASTER_IMAGE" "$AGENTSMASTER_GATEWAY_IMAGE"',
             "bash", str(self.package / ".env.example")],
            env={"PATH": os.defpath}, text=True, capture_output=True, check=True,
        )
        self.assertEqual(result.stdout.splitlines(), ["agentscommander:local", "agentscommander-gateway:local"])

    def test_compose_defaults_and_overrides_select_the_same_app_for_gateway_build(self):
        lines = (self.package / "compose.yaml").read_text(encoding="utf-8").splitlines()
        app = mapping(lines, "x-app", 0)
        services = mapping(lines, "services", 0)
        gateway = mapping(services, "gateway", 2)
        build = mapping(gateway, "build", 4)
        args = mapping(build, "args", 6)
        expressions = (value(app, "image", 2), value(gateway, "image", 4), value(args, "APP_IMAGE", 8))
        self.assertEqual([resolve(expression, {}) for expression in expressions],
                         ["agentscommander:local", "agentscommander-gateway:local", "agentscommander:local"])
        environment = {"AGENTSMASTER_IMAGE": "registry.example/app:42",
                       "AGENTSMASTER_GATEWAY_IMAGE": "registry.example/gateway:42"}
        self.assertEqual([resolve(expression, environment) for expression in expressions],
                         ["registry.example/app:42", "registry.example/gateway:42", "registry.example/app:42"])
        self.assertEqual(value(lines, "name", 0), "agentsmaster")

    def test_standalone_gateway_build_uses_the_product_app_image(self):
        lines = (self.package / "gateway/Dockerfile").read_text(encoding="utf-8").splitlines()
        defaults = [line.removeprefix("ARG APP_IMAGE=") for line in lines if line.startswith("ARG APP_IMAGE=")]
        self.assertEqual(defaults, ["agentscommander:local"])


class ReleaseWorkflowImages(unittest.TestCase):
    def setUp(self):
        scratch = tempfile.TemporaryDirectory()
        self.addCleanup(scratch.cleanup)
        self.root = Path(scratch.name)

    def test_package_workflow_records_the_versioned_product_image(self):
        # The workflow expects a checkout as its working directory. Symlinks provide the real
        # inputs while its build.json and archive stay inside the temporary checkout.
        checkout = self.root / "checkout"
        checkout.mkdir()
        for name in ("contracts", "ops", "docs", "LICENSE", "NOTICE", "THIRD_PARTY_NOTICES.md", ".dockerignore"):
            (checkout / name).symlink_to(ROOT / name, target_is_directory=(ROOT / name).is_dir())
        runner = self.root / "runner"
        runner.mkdir()
        environment = dict(os.environ, RUNNER_TEMP=str(runner), REQUESTED_VERSION="1.2.3", REF_NAME="ignored")
        subprocess.run(["bash", "-e"], input=workflow_script("Assemble and verify the install package"),
                       cwd=checkout, env=environment, text=True, capture_output=True, check=True)
        package = Path(json.loads((checkout / "build.json").read_text(encoding="utf-8"))["package"])
        manifest, _ = package_installer.verify(package)
        self.assertEqual(manifest["image"], "agentscommander:1.2.3")
        self.assertTrue((runner / "agentscommander-1.2.3-install.tar.gz").is_file())

    def test_image_workflow_builds_and_checks_one_product_image(self):
        bin_dir = self.root / "bin"
        bin_dir.mkdir()
        log = self.root / "docker-calls.jsonl"
        docker = bin_dir / "docker"
        docker.write_text(textwrap.dedent("""\
            #!/usr/bin/env python3
            import json, os, pathlib, sys
            args = sys.argv[1:]
            with open(os.environ["DOCKER_CALLS"], "a", encoding="utf-8") as out:
                out.write(json.dumps(args) + "\\n")
            if args[0] == "create":
                print("container-id")
            elif args[:2] == ["image", "inspect"]:
                print("[]")
            elif args[0] == "run":
                if "-e" in args and "test" in args:
                    sys.exit(1)
                # Every probe states its own entrypoint: `-c` carries a shell test, and the only
                # question this stand-in can answer is "does the forbidden path exist" -- it does not.
                if "-c" in args:
                    script = args[args.index("-c") + 1]
                    sys.exit(1 if script.startswith("test -e ") else 0)
                if any(item.endswith("install-init.py") for item in args):
                    # The stage's first mount is its config directory; write where compose mounts it.
                    mount = pathlib.Path(args[args.index("-v") + 1].split(":", 1)[0])
                    (mount / "install.properties").touch()
                    (mount / "install.marker").touch()
                if any(item.endswith("migrate.py") for item in args):
                    contract = json.loads(pathlib.Path("contracts/release-contract.json").read_bytes())
                    target = str(contract["expectedSchemaVersion"])
                    from_version = args[args.index("--expected-from") + 1]
                    to_version = args[args.index("--expected-to") + 1]
                    if from_version != "0" or to_version != target:
                        sys.exit("unexpected migration version for a fresh install")
                    print(f"MIGRATION_MIGRATE_OK schema=am from=0 to={target}")
        """), encoding="utf-8")
        docker.chmod(0o755)
        environment = dict(os.environ, PATH=str(bin_dir) + os.pathsep + os.defpath,
                           DOCKER_CALLS=str(log), RUNNER_TEMP=str(self.root),
                           # The install step declares this at step level and the script reads it
                           # under `set -u`; the stand-in runs the script without that step context.
                           PGPASSWORD="ci_only_postgres_admin")
        (self.root / "contracts").symlink_to(ROOT / "contracts", target_is_directory=True)
        for name in ("Build the release image", "The image contains no credentials, build cache or private tree",
                     "Install stage against a real database", "Record the digest and the OS package inventory"):
            subprocess.run(["bash", "-e"], input=workflow_script(name), cwd=self.root,
                           env=environment, text=True, capture_output=True, check=True)
        calls = [json.loads(line) for line in log.read_text(encoding="utf-8").splitlines()]
        image_calls = [call for call in calls if call[0] != "rm"]
        self.assertGreater(len(image_calls), 10)
        for call in image_calls:
            with self.subTest(call=call):
                self.assertIn("agentscommander:ci", call)


if __name__ == "__main__":
    unittest.main()
