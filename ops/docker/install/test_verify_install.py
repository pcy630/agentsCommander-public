"""R6 unit tests: the read-only installation verifier.

Runs on Windows as well as Linux: the verifier itself skips the POSIX-only assertions there, so the
same code that guards a production host is reviewable on a workstation.

    python -m unittest discover -s ops/docker/install -p 'test_*.py' -v
"""
import base64
import json
import os
import shutil
import sys
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
if str(HERE) not in sys.path:
    sys.path.insert(0, str(HERE))

import install_init  # noqa: E402
import layout  # noqa: E402
import verify_install  # noqa: E402

POSIX = os.name == "posix"

SAFE_COMPOSE = """\
name: agentsmaster
services:
  db:
    image: postgres:18.6
  app:
    image: ${AGENTSMASTER_IMAGE:-agentscommander:local}
    volumes:
      - ./config:/etc/agentsmaster:ro
  gateway:
    image: ${AGENTSMASTER_GATEWAY_IMAGE:-agentscommander-gateway:local}
    read_only: true
"""

# A structurally valid Ed25519 SPKI PEM: only the header/footer, the base64 body and the DER SEQUENCE
# byte are inspected, and no signature is verified here, so a synthetic 44-byte key is the honest
# fixture.
PUBLIC_KEY = ("-----BEGIN PUBLIC KEY-----\n"
              + base64.b64encode(b"\x30\x2a\x30\x05\x06\x03\x2b\x65\x70\x03\x21\x00"
                                 + b"\x01" * 32).decode("ascii")
              + "\n-----END PUBLIC KEY-----\n")


def private(path, mode):
    """Create the directory and, on POSIX, give it exactly the mode the installer would."""
    path.mkdir(parents=True, exist_ok=True)
    if POSIX:
        os.chmod(path, mode)
    return path


def secret(path, data):
    path.write_bytes(data)
    if POSIX:
        os.chmod(path, 0o600)
    return path


class Installation:
    """A clean host installation directory, built the way install-init builds it."""

    def __init__(self, test):
        self.root = Path(tempfile.mkdtemp(prefix="am-r6-"))
        test.addCleanup(shutil.rmtree, self.root, ignore_errors=True)
        self.config = private(self.root / "config", 0o700)
        self.data = private(self.root / "data", 0o700)
        private(self.root / "db", 0o700)
        private(self.config / "evidence", 0o700)
        for name in verify_install.DATA_DIRECTORIES:
            private(self.data / name, 0o700)
        self.identities = install_init.new_identities()
        secret(self.config / "install.properties",
               install_init.render(install_init.install_properties(self.identities)).encode("utf-8"))
        secret(self.config / "install.marker",
               install_init.render({key: self.identities[key]
                                    for key in install_init.IDENTITY_KEYS}).encode("utf-8"))
        secret(self.config / "db.properties",
               install_init.render({"url": "jdbc:postgresql://db:5432/agentsmaster",
                                    "username": "am_app", "password": "x" * 32,
                                    "schema": "am"}).encode("utf-8"))
        secret(self.config / "auth.key", b"k" * 32)
        (self.config / "trust-public.pem").write_text(PUBLIC_KEY, encoding="ascii")
        (self.root / "compose.yaml").write_text(SAFE_COMPOSE, encoding="utf-8")

    def verify(self):
        output = __import__("io").StringIO()
        code = verify_install.main(["--root", str(self.root)], out=output)
        return code, json.loads(output.getvalue()), output.getvalue()


class VerifyInstallTests(unittest.TestCase):
    def setUp(self):
        self.installation = Installation(self)

    def test_a_clean_install_is_ok(self):
        code, body, line = self.installation.verify()
        self.assertEqual(0, code, body)
        self.assertEqual("OK", body["result"])
        self.assertNotIn("reason", body)
        self.assertTrue(all(entry["ok"] for entry in body["checks"]), body)
        # One line, machine readable: the smoke script and CI both read exactly one JSON document.
        self.assertEqual(1, len(line.strip().splitlines()))
        self.assertEqual(len(verify_install.DATA_DIRECTORIES),
                         len([entry for entry in body["checks"]
                              if entry["name"] in {"data." + name
                                                   for name in verify_install.DATA_DIRECTORIES}]))

    def test_a_missing_marker_is_refused(self):
        (self.installation.config / "install.marker").unlink()
        code, body, _ = self.installation.verify()
        self.assertEqual(2, code)
        self.assertEqual("REFUSED", body["result"])
        self.assertEqual("MISSING", body["reason"])
        self.assertFalse(self.check(body, "install.marker")["ok"])

    def test_marker_drift_is_refused(self):
        marker = self.installation.config / "install.marker"
        drifted = dict(self.installation.identities, **{"deployment.id": "deployment-someone-else"})
        marker.write_text(install_init.render({key: drifted[key]
                                               for key in install_init.IDENTITY_KEYS}),
                          encoding="utf-8")
        if POSIX:
            os.chmod(marker, 0o600)
        code, body, _ = self.installation.verify()
        self.assertEqual(2, code)
        self.assertEqual("MISMATCH", self.check(body, "install.marker")["reason"])

    def test_an_edited_path_in_install_properties_is_refused(self):
        properties = self.installation.config / "install.properties"
        text = properties.read_text(encoding="utf-8").replace(
            layout.EVIDENCE_ROOT, "/srv/someone-else/evidence")
        properties.write_text(text, encoding="utf-8")
        if POSIX:
            os.chmod(properties, 0o600)
        code, body, _ = self.installation.verify()
        self.assertEqual(2, code)
        self.assertEqual("PATH", self.check(body, "install.properties")["reason"])

    def test_a_missing_data_directory_is_refused(self):
        shutil.rmtree(self.installation.data / "live")
        code, body, _ = self.installation.verify()
        self.assertEqual(2, code)
        self.assertEqual("NOT_A_DIRECTORY", self.check(body, "data.live")["reason"])

    def test_a_missing_evidence_directory_is_refused(self):
        shutil.rmtree(self.installation.config / "evidence")
        code, body, _ = self.installation.verify()
        self.assertEqual(2, code)
        self.assertEqual("NOT_A_DIRECTORY", self.check(body, "evidence.directory")["reason"])

    def test_a_private_key_instead_of_a_public_one_is_refused(self):
        (self.installation.config / "trust-public.pem").write_text(
            "-----BEGIN PRIVATE KEY-----\nMAMCAQA=\n-----END PRIVATE KEY-----\n", encoding="ascii")
        code, body, _ = self.installation.verify()
        self.assertEqual(2, code)
        self.assertEqual("PRIVATE_KEY", self.check(body, "trust-public.pem")["reason"])

    def test_an_absent_public_key_is_refused(self):
        (self.installation.config / "trust-public.pem").unlink()
        code, body, _ = self.installation.verify()
        self.assertEqual(2, code)
        self.assertEqual("MISSING", self.check(body, "trust-public.pem")["reason"])

    def test_a_short_auth_key_is_refused(self):
        secret(self.installation.config / "auth.key", b"short")
        code, body, _ = self.installation.verify()
        self.assertEqual(2, code)
        self.assertEqual("LENGTH", self.check(body, "auth.key")["reason"])

    @unittest.skipUnless(POSIX, "POSIX permissions do not exist on this platform")
    def test_wrong_permissions_are_refused(self):
        os.chmod(self.installation.config, 0o755)
        code, body, _ = self.installation.verify()
        self.assertEqual(2, code)
        self.assertEqual("PERMISSIONS", self.check(body, "config.directory")["reason"])

    @unittest.skipUnless(POSIX, "POSIX permissions do not exist on this platform")
    def test_a_world_readable_secret_is_refused(self):
        os.chmod(self.installation.config / "db.properties", 0o644)
        code, body, _ = self.installation.verify()
        self.assertEqual(2, code)
        self.assertEqual("PERMISSIONS", self.check(body, "file.db.properties")["reason"])

    def test_a_privileged_compose_file_is_refused(self):
        compose = self.installation.root / "compose.yaml"
        compose.write_text(SAFE_COMPOSE + "    privileged: true\n", encoding="utf-8")
        code, body, _ = self.installation.verify()
        self.assertEqual(2, code)
        self.assertEqual("PRIVILEGED", self.check(body, "compose.yaml")["reason"])

    def test_a_mounted_docker_socket_is_refused(self):
        compose = self.installation.root / "compose.yaml"
        compose.write_text(SAFE_COMPOSE + "      - /var/run/docker.sock:/var/run/docker.sock\n",
                           encoding="utf-8")
        code, body, _ = self.installation.verify()
        self.assertEqual(2, code)
        self.assertEqual("DOCKER_SOCKET", self.check(body, "compose.yaml")["reason"])

    def test_host_networking_is_refused(self):
        compose = self.installation.root / "compose.yaml"
        compose.write_text(SAFE_COMPOSE + "    network_mode: host\n", encoding="utf-8")
        code, body, _ = self.installation.verify()
        self.assertEqual(2, code)
        self.assertEqual("HOST_NETWORK", self.check(body, "compose.yaml")["reason"])

    def test_a_compose_file_without_the_three_services_is_refused(self):
        (self.installation.root / "compose.yaml").write_text("name: agentsmaster\nservices: {}\n",
                                                             encoding="utf-8")
        code, body, _ = self.installation.verify()
        self.assertEqual(2, code)
        self.assertEqual("SERVICES_MISSING", self.check(body, "compose.yaml")["reason"])

    def test_a_usage_error_is_a_refusal(self):
        output = __import__("io").StringIO()
        code = verify_install.main(["--root"], out=output,
                                   err=__import__("io").StringIO())
        self.assertEqual(2, code)
        self.assertEqual("USAGE", json.loads(output.getvalue())["reason"])

    @staticmethod
    def check(body, name):
        return next(entry for entry in body["checks"] if entry["name"] == name)


class LayoutConsistencyTests(unittest.TestCase):
    """The verifier and the installer must describe one layout, not two."""

    def test_fixed_paths_are_the_installer_values(self):
        properties = install_init.install_properties(install_init.new_identities())
        for key, value in verify_install.FIXED_PATHS.items():
            self.assertEqual(properties[key], value, key)

    def test_the_verified_keys_are_exactly_the_installed_keys(self):
        self.assertEqual(set(install_init.INSTALL_KEYS), set(verify_install.INSTALL_KEYS))
        self.assertEqual(13, len(verify_install.INSTALL_KEYS))
        self.assertEqual(tuple(install_init.DB_KEYS), verify_install.DB_KEYS)

    def test_the_verified_data_directories_are_the_image_directories(self):
        self.assertEqual(tuple(Path(directory).name for directory in layout.DATA_DIRS),
                         verify_install.DATA_DIRECTORIES)


if __name__ == "__main__":
    unittest.main()
