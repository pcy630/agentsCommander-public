"""Guards on the CI definitions themselves.

These are not style checks. Each one protects a property the release pipeline promised:

* the pull-request workflow reads no secret, so a fork PR cannot reach a token;
* the release workflow publishes nothing and carries no registry credential;
* both workflows pin every action by commit id, so a tag cannot be moved under us;
* no workflow interpolates an untrusted input straight into a `run:` block.
"""

from __future__ import annotations

import json
import re
import unittest
from pathlib import Path

WORKFLOWS = Path(__file__).resolve().parents[2] / ".github" / "workflows"
PR_WORKFLOW = WORKFLOWS / "public-verify.yml"
RELEASE_WORKFLOW = WORKFLOWS / "docker-release.yml"
ACTION = re.compile(r"uses:\s*([^\s#]+)")


def text(path):
    """The whole file, comments included."""
    return path.read_text(encoding="utf-8")


def code(path):
    """Only the executable lines: a comment that names a forbidden pattern is documentation."""
    return "\n".join(line for line in text(path).splitlines() if not line.lstrip().startswith("#"))


class PullRequestPath(unittest.TestCase):
    def test_the_pr_workflow_reads_no_secret(self):
        body = code(PR_WORKFLOW)
        self.assertNotIn("secrets.", body, "the pull-request path must not read a secret")

    def test_the_pr_workflow_runs_the_container_tool_tests(self):
        body = code(PR_WORKFLOW)
        self.assertIn("ops/docker", body, "container tools are not exercised on the PR path")


class ReleasePath(unittest.TestCase):
    def setUp(self):
        self.body = code(RELEASE_WORKFLOW)

    def test_the_release_workflow_publishes_nothing(self):
        for forbidden in ("docker login", "docker push", "registry-password", "REGISTRY_TOKEN"):
            self.assertNotIn(forbidden, self.body, "publishing belongs to the final delivery, not preparation")

    def test_the_release_workflow_requests_read_only_permissions(self):
        self.assertIn("permissions:\n  contents: read", self.body)

    def test_no_secret_is_referenced_anywhere_in_preparation(self):
        self.assertNotIn("secrets.", self.body)

    def test_the_release_workflow_migrates_to_the_declared_schema(self):
        self.assertIn("contracts/release-contract.json", self.body)
        self.assertIn('["expectedSchemaVersion"]', self.body)
        self.assertIn('--expected-from 0 --expected-to "$schema_version"', self.body)
        self.assertIn('MIGRATION_MIGRATE_OK schema=am from=0 to=$schema_version', self.body)

    def test_shipped_postgres_schema_pin_matches_the_release_contract(self):
        repo = WORKFLOWS.parents[1]
        expected = json.loads((repo / "contracts/release-contract.json").read_bytes())["expectedSchemaVersion"]
        pins = json.loads((repo / "ops/docker/images.lock.json").read_bytes())["non_image_pins"]
        self.assertEqual([str(expected)], [pin["version"] for pin in pins if pin["what"] == "postgres schema head"])

    def test_the_tag_build_is_triggered_only_by_a_tag_or_a_dispatch(self):
        self.assertIn("tags: [ 'v*' ]", self.body)
        self.assertIn("workflow_dispatch", self.body)


class ActionPinning(unittest.TestCase):
    def test_every_action_is_pinned_by_commit(self):
        for workflow in sorted(WORKFLOWS.glob("*.yml")):
            for reference in ACTION.findall(text(workflow)):
                if reference.startswith("./"):
                    continue
                self.assertRegex(reference, r"@[0-9a-f]{40}$",
                                 f"{workflow.name}: action is not pinned to a commit: {reference}")


class NoInputInterpolation(unittest.TestCase):
    """`${{ inputs.x }}` inside `run:` is shell injection. Inputs belong in `env:`."""

    def test_no_expression_is_interpolated_into_a_shell_step(self):
        for workflow in sorted(WORKFLOWS.glob("*.yml")):
            for line in text(workflow).splitlines():
                stripped = line.strip()
                if not stripped.startswith("run:"):
                    continue
                self.assertNotIn("${{", stripped,
                                 f"{workflow.name}: put the expression in env: instead of run:")


if __name__ == "__main__":
    unittest.main()
