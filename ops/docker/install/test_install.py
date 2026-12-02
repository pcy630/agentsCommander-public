"""R5 unit tests: PID1 entrypoint argv, private install init, migration wrapper.

Runs on Windows as well as Linux (no /proc, no POSIX-only assertion outside an `os.name == "posix"`
guard) because the packaged image is verified on Linux, but the logic has to be reviewable and
regressible on a developer workstation.

    python -m unittest discover -s ops/docker/install -p 'test_*.py' -v
"""
import io
import os
import shutil
import stat
import sys
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
if str(HERE) not in sys.path:
    sys.path.insert(0, str(HERE))

import entrypoint  # noqa: E402
import install_init  # noqa: E402
import layout  # noqa: E402
import migrate  # noqa: E402

POSIX = os.name == "posix"


def temporary_directory(test):
    directory = Path(tempfile.mkdtemp(prefix="am-r5-"))
    test.addCleanup(shutil.rmtree, directory, ignore_errors=True)
    return directory


class FakeExec:
    """Records the execv call and what the filesystem looked like at that moment."""

    def __init__(self, probe=None):
        self.calls = []
        self.probe = probe

    def __call__(self, executable, arguments):
        observed = None if self.probe is None else self.probe()
        self.calls.append((executable, list(arguments), observed))

    @property
    def arguments(self):
        return self.calls[-1][1]


class EntrypointTests(unittest.TestCase):
    def setUp(self):
        self.root = temporary_directory(self)
        self.env = {
            "AGENTSMASTER_DEPLOYMENT_DIR": str(self.root),
            # Same shape as the image default (/var/lib/agentsmaster/live/live.json), relocated so
            # the test can prove the file is removed before execv.
            "AGENTSMASTER_LIVE_IDENTITY": str(self.root / "live" / "live.json"),
        }

    def live_identity(self):
        return self.root / "live" / "live.json"

    def test_oneshot_commands_are_passed_through_untouched(self):
        for command in entrypoint.ONESHOT:
            with self.subTest(command=command):
                tail = ["--db-config", "/etc/agentsmaster/db.properties"]
                arguments = entrypoint.build_argv([command, *tail], {}, java="/fake/java")
                self.assertEqual(["/fake/java", "-XX:+ExitOnOutOfMemoryError", "-jar",
                                  layout.APP_JAR, command, *tail], arguments)
                self.assertFalse([value for value in arguments
                                  if value.startswith("--agentsmaster.")], arguments)
                self.assertFalse([value for value in arguments
                                  if value.startswith("--server.")], arguments)

    def test_ordinary_start_has_every_required_argument(self):
        arguments = entrypoint.build_argv([], self.env, java="/fake/java")
        self.assertEqual([
            "/fake/java",
            "-XX:+ExitOnOutOfMemoryError",
            "-jar",
            "/opt/agentsmaster/app/app.jar",
            "--spring.config.additional-location=optional:file:/etc/agentsmaster/web.properties",
            "--agentsmaster.process.supervisor=container",
            "--agentsmaster.container.install-config=/etc/agentsmaster/install.properties",
            "--agentsmaster.auth.key-file=/etc/agentsmaster/auth.key",
            "--agentsmaster.deployment.dir=" + str(self.root),
            "--agentsmaster.projects.dir=" + str(self.root / "projects"),
            "--agentsmaster.attachments.dir=" + str(self.root / "attachments"),
            "--agentsmaster.log.dir=" + str(self.root / "logs"),
            "--agentsmaster.release.expected-schema-version=" + layout.release_schema_version(),
            "--server.port=8080",
            "--server.address=127.0.0.1",
        ], arguments)

    def test_ordinary_start_honours_every_override(self):
        env = {
            "AGENTSMASTER_DEPLOYMENT_DIR": str(self.root / "deploy"),
            "AGENTSMASTER_PROJECTS_DIR": str(self.root / "elsewhere" / "projects"),
            "AGENTSMASTER_ATTACHMENTS_DIR": str(self.root / "elsewhere" / "attachments"),
            "AGENTSMASTER_LOG_DIR": str(self.root / "elsewhere" / "logs"),
            "AGENTSMASTER_RELEASE_EXPECTED_SCHEMA_VERSION": "34",
            "AGENTSMASTER_WEB_PORT": "18080",
            "AGENTSMASTER_BIND_ADDRESS": "0.0.0.0",
            "AGENTSMASTER_LIVE_IDENTITY": str(self.root / "custom" / "live.json"),
            "AGENTSMASTER_JAVA": "/custom/java",
        }
        arguments = entrypoint.build_argv([], env)
        self.assertEqual("/custom/java", arguments[0])
        self.assertIn("--agentsmaster.deployment.dir=" + str(self.root / "deploy"), arguments)
        self.assertIn("--agentsmaster.projects.dir=" + str(self.root / "elsewhere" / "projects"),
                      arguments)
        self.assertIn("--agentsmaster.attachments.dir="
                      + str(self.root / "elsewhere" / "attachments"), arguments)
        self.assertIn("--agentsmaster.log.dir=" + str(self.root / "elsewhere" / "logs"), arguments)
        self.assertIn("--agentsmaster.release.expected-schema-version=34", arguments)
        self.assertIn("--server.port=18080", arguments)
        self.assertIn("--server.address=0.0.0.0", arguments)

    def test_ordinary_start_removes_the_stale_live_identity_before_exec(self):
        self.live_identity().parent.mkdir(parents=True)
        self.live_identity().write_text("{\"stale\":true}", encoding="utf-8")
        execv = FakeExec(probe=self.live_identity().exists)
        code = entrypoint.main([], self.env, execv=execv, err=io.StringIO())
        self.assertEqual(0, code)
        self.assertFalse(self.live_identity().exists())
        self.assertEqual(1, len(execv.calls))
        self.assertEqual(False, execv.calls[0][2])
        self.assertEqual(entrypoint.java_executable(self.env), execv.arguments[0])
        self.assertEqual(layout.APP_JAR, execv.arguments[3])

    def test_ordinary_start_keeps_the_private_live_directory(self):
        self.live_identity().parent.mkdir(parents=True)
        entrypoint.main([], self.env, execv=FakeExec(), err=io.StringIO())
        self.assertTrue(self.live_identity().parent.is_dir())

    def test_oneshot_never_touches_the_live_identity(self):
        self.live_identity().parent.mkdir(parents=True)
        self.live_identity().write_text("{\"live\":true}", encoding="utf-8")
        execv = FakeExec()
        code = entrypoint.main(["--container-control", "status"], self.env, execv=execv,
                               err=io.StringIO())
        self.assertEqual(0, code)
        self.assertEqual('{"live":true}', self.live_identity().read_text(encoding="utf-8"))
        self.assertEqual(["--container-control", "status"], execv.arguments[4:])

    def test_invalid_port_refuses_without_starting_the_jvm(self):
        execv = FakeExec()
        errors = io.StringIO()
        code = entrypoint.main([], dict(self.env, AGENTSMASTER_WEB_PORT="8o80"), execv=execv,
                               err=errors)
        self.assertEqual(2, code)
        self.assertEqual([], execv.calls)
        self.assertIn("AGENTSMASTER_WEB_PORT", errors.getvalue())
        self.assertEqual(1, len(errors.getvalue().strip().splitlines()))

    def test_invalid_schema_version_refuses(self):
        errors = io.StringIO()
        code = entrypoint.main([], dict(self.env,
                                        AGENTSMASTER_RELEASE_EXPECTED_SCHEMA_VERSION="0"),
                               execv=FakeExec(), err=errors)
        self.assertEqual(2, code)
        self.assertIn("AGENTSMASTER_RELEASE_EXPECTED_SCHEMA_VERSION", errors.getvalue())

    def test_relative_directory_refuses(self):
        errors = io.StringIO()
        code = entrypoint.main([], {"AGENTSMASTER_DEPLOYMENT_DIR": "var/lib/agentsmaster"},
                               execv=FakeExec(), err=errors)
        self.assertEqual(2, code)
        self.assertIn("AGENTSMASTER_DEPLOYMENT_DIR", errors.getvalue())

    def test_invalid_bind_address_refuses(self):
        errors = io.StringIO()
        code = entrypoint.main([], dict(self.env, AGENTSMASTER_BIND_ADDRESS="127.0.0.1 --evil"),
                               execv=FakeExec(), err=errors)
        self.assertEqual(2, code)
        self.assertIn("AGENTSMASTER_BIND_ADDRESS", errors.getvalue())

    def test_extra_arguments_are_appended_last(self):
        arguments = entrypoint.build_argv(["--logging.level.root=DEBUG"], self.env,
                                          java="/fake/java")
        self.assertEqual("--logging.level.root=DEBUG", arguments[-1])
        self.assertIn("--agentsmaster.process.supervisor=container", arguments)

    def test_a_container_wildcard_bind_permits_the_container_network(self):
        """The gateway is the only published port, so the app binds the container wildcard."""
        arguments = entrypoint.build_argv([], dict(self.env, AGENTSMASTER_BIND_ADDRESS="0.0.0.0"),
                                          java="/fake/java")
        self.assertIn("--agentsmaster.auth.container-network=true", arguments)

    def test_the_container_network_permission_can_be_withheld(self):
        env = dict(self.env, AGENTSMASTER_BIND_ADDRESS="::",
                   AGENTSMASTER_AUTH_CONTAINER_NETWORK="false")
        arguments = entrypoint.build_argv([], env, java="/fake/java")
        self.assertIn("--agentsmaster.auth.container-network=false", arguments)

    def test_a_loopback_bind_never_mentions_the_container_network(self):
        arguments = entrypoint.build_argv([], self.env, java="/fake/java")
        self.assertFalse([value for value in arguments
                          if value.startswith("--agentsmaster.auth.container-network")], arguments)

    def test_a_malformed_container_network_value_is_refused(self):
        errors = io.StringIO()
        execv = FakeExec()
        code = entrypoint.main([], dict(self.env, AGENTSMASTER_BIND_ADDRESS="0.0.0.0",
                                        AGENTSMASTER_AUTH_CONTAINER_NETWORK="yes"),
                               execv=execv, err=errors)
        self.assertEqual(2, code)
        self.assertEqual([], execv.calls)
        self.assertIn("AGENTSMASTER_AUTH_CONTAINER_NETWORK", errors.getvalue())


class InstallInitTests(unittest.TestCase):
    def setUp(self):
        self.root = temporary_directory(self)
        self.env = {
            "AGENTSMASTER_DB_URL": "jdbc:postgresql://db:5432/agentsmaster",
            "AGENTSMASTER_DB_USERNAME": "am_app",
            "AGENTSMASTER_DB_SCHEMA": "am",
        }
        self.config = layout.container_path(self.root, layout.CONFIG_DIR)
        self.properties = self.config / "install.properties"
        self.marker = self.config / "install.marker"
        self.database = self.config / "db.properties"
        self.auth = self.config / "auth.key"

    def install(self, env=None):
        output, errors = io.StringIO(), io.StringIO()
        code = install_init.main(["--root", str(self.root)], dict(self.env if env is None else env),
                                 out=output, err=errors)
        return code, output.getvalue(), errors.getvalue()

    @staticmethod
    def parse(path):
        values = {}
        for line in path.read_text(encoding="utf-8").splitlines():
            if not line.strip() or line.startswith("#"):
                continue
            key, _, value = line.partition("=")
            values[key] = value
        return values

    def test_fresh_install_creates_the_whole_private_layout(self):
        code, output, errors = self.install()
        self.assertEqual(0, code, errors)
        self.assertEqual("INSTALL_INIT_OK state=CREATED\n", output)

        properties = self.parse(self.properties)
        self.assertEqual(set(install_init.INSTALL_KEYS), set(properties))
        self.assertEqual(13, len(properties))
        for key in ("installation.id", "deployment.id", "storage.id"):
            self.assertRegex(properties[key], r"^[A-Za-z0-9][A-Za-z0-9_.:-]{0,511}$")
        for key in ("restore.epoch", "install.operation"):
            self.assertRegex(properties[key], r"^[0-9a-f]{64}$")

        marker = self.parse(self.marker)
        self.assertEqual(set(install_init.IDENTITY_KEYS), set(marker))
        self.assertEqual(5, len(marker))
        for key in install_init.IDENTITY_KEYS:
            self.assertEqual(properties[key], marker[key], key)

        database = self.parse(self.database)
        self.assertEqual({"url", "username", "password", "schema"}, set(database))
        self.assertEqual("jdbc:postgresql://db:5432/agentsmaster", database["url"])
        self.assertEqual("am", database["schema"])
        self.assertGreaterEqual(len(database["password"]), 32)

        self.assertEqual(32, len(self.auth.read_bytes()))
        self.assertTrue(layout.container_path(self.root, layout.EVIDENCE_ROOT).is_dir())
        for directory in layout.DATA_DIRS:
            self.assertTrue(layout.container_path(self.root, directory).is_dir(), directory)

        self.assertNotIn(database["password"], output)
        self.assertNotIn(database["password"], errors)

    def test_an_operator_supplied_database_password_is_recorded_and_never_printed(self):
        """Compose creates the database with this value; a generated one could never match it."""
        secret = "s3cret-passphrase_0123456789abcdef"
        code, output, errors = self.install(dict(self.env, AGENTSMASTER_DB_PASSWORD=secret))
        self.assertEqual(0, code, errors)
        self.assertEqual(secret, self.parse(self.database)["password"])
        self.assertNotIn(secret, output)
        self.assertNotIn(secret, errors)

    def test_a_malformed_database_password_is_refused_before_anything_is_written(self):
        code, _, errors = self.install(dict(self.env, AGENTSMASTER_DB_PASSWORD="not a\npassword"))
        self.assertEqual(2, code)
        self.assertIn("AGENTSMASTER_DB_PASSWORD", errors)
        self.assertFalse(self.database.exists())
        self.assertFalse(self.properties.exists())

    def test_a_recorded_database_password_wins_over_the_environment(self):
        self.assertEqual(0, self.install()[0])
        recorded = self.parse(self.database)["password"]
        code, output, errors = self.install(dict(self.env, AGENTSMASTER_DB_PASSWORD="x" * 32))
        self.assertEqual(0, code, errors)
        self.assertEqual("INSTALL_INIT_OK state=EXISTING\n", output)
        self.assertEqual(recorded, self.parse(self.database)["password"])

    def test_recorded_paths_are_the_container_absolute_layout(self):
        self.install()
        properties = self.parse(self.properties)
        self.assertEqual(layout.INSTALL_MARKER, properties["install.marker"])
        self.assertEqual(layout.TRUST_PUBLIC_KEY, properties["trust.public-key"])
        self.assertEqual(layout.EVIDENCE_ROOT, properties["evidence.root"])
        self.assertEqual(layout.LIVE_IDENTITY, properties["live.identity"])
        self.assertEqual(layout.HELPER_EXECUTABLE, properties["helper.executable"])
        self.assertEqual(layout.HELPER_SCRIPT, properties["helper.script"])
        self.assertEqual(layout.HELPER_STATE_ROOT, properties["helper.state-root"])
        self.assertEqual(layout.HELPER_SOCKET_ROOT, properties["helper.socket-root"])
        # The trust key is the host's (R4): the installer must not create one.
        self.assertFalse(layout.container_path(self.root, layout.TRUST_PUBLIC_KEY).exists())

    def test_second_run_is_existing_and_changes_nothing(self):
        self.assertEqual(0, self.install()[0])
        recorded = {path: path.read_bytes() for path in
                    (self.properties, self.marker, self.database, self.auth)}
        code, output, errors = self.install()
        self.assertEqual(0, code, errors)
        self.assertEqual("INSTALL_INIT_OK state=EXISTING\n", output)
        for path, payload in recorded.items():
            self.assertEqual(payload, path.read_bytes(), path.name)

    def test_marker_drift_is_refused_without_rewriting_anything(self):
        self.assertEqual(0, self.install()[0])
        properties_before = self.properties.read_bytes()
        database_before = self.database.read_bytes()
        marker = self.parse(self.marker)
        drifted = dict(marker, **{"deployment.id": "deployment-someone-else"})
        self.marker.write_text(install_init.render({key: drifted[key]
                                                    for key in install_init.IDENTITY_KEYS}),
                               encoding="utf-8")
        code, output, _ = self.install()
        self.assertEqual(3, code)
        self.assertEqual("INSTALL_INIT_REFUSED reason=INSTALL_MARKER_MISMATCH\n", output)
        self.assertEqual(properties_before, self.properties.read_bytes())
        self.assertEqual(database_before, self.database.read_bytes())

    def test_half_present_identity_record_is_refused(self):
        self.assertEqual(0, self.install()[0])
        properties_before = self.properties.read_bytes()
        self.marker.unlink()
        code, output, _ = self.install()
        self.assertEqual(3, code)
        self.assertEqual("INSTALL_INIT_REFUSED reason=INSTALL_IDENTITY_INCOMPLETE\n", output)
        self.assertEqual(properties_before, self.properties.read_bytes())
        self.assertFalse(self.marker.exists())

    def test_edited_identity_key_is_refused(self):
        self.assertEqual(0, self.install()[0])
        properties = self.parse(self.properties)
        self.properties.write_text(
            install_init.render(dict(properties, **{"install.operation": "0" * 64})),
            encoding="utf-8")
        code, output, _ = self.install()
        self.assertEqual(3, code)
        self.assertEqual("INSTALL_INIT_REFUSED reason=INSTALL_MARKER_MISMATCH\n", output)

    def test_missing_record_next_to_deployment_data_is_refused(self):
        projects = layout.container_path(self.root, layout.PROJECTS_DIR)
        projects.mkdir(parents=True)
        (projects / "existing-project").write_text("x", encoding="utf-8")
        code, output, _ = self.install()
        self.assertEqual(3, code)
        self.assertEqual("INSTALL_INIT_REFUSED reason=INSTALL_STATE_WITHOUT_RECORD\n", output)
        self.assertFalse(self.properties.exists())
        self.assertFalse(self.marker.exists())

    def test_interrupted_first_run_repairs_only_the_missing_secret(self):
        self.assertEqual(0, self.install()[0])
        properties_before = self.properties.read_bytes()
        self.auth.unlink()
        code, output, _ = self.install()
        self.assertEqual(0, code)
        self.assertEqual("INSTALL_INIT_OK state=REPAIRED\n", output)
        self.assertEqual(properties_before, self.properties.read_bytes())
        self.assertEqual(32, len(self.auth.read_bytes()))

    def test_truncated_auth_key_is_refused_not_regenerated(self):
        self.assertEqual(0, self.install()[0])
        self.auth.write_bytes(b"short")
        code, output, _ = self.install()
        self.assertEqual(3, code)
        self.assertEqual("INSTALL_INIT_REFUSED reason=AUTH_KEY_INVALID\n", output)
        self.assertEqual(b"short", self.auth.read_bytes())

    def test_symlinked_install_properties_is_refused(self):
        if not hasattr(os, "symlink"):
            self.skipTest("symlinks unavailable")
        self.assertEqual(0, self.install()[0])
        target = self.properties
        outside = self.root / "outside.properties"
        outside.write_bytes(target.read_bytes())
        target.unlink()
        try:
            os.symlink(outside, target)
        except (OSError, NotImplementedError):
            self.skipTest("symlink requires privileges on this platform")
        code, output, _ = self.install()
        self.assertEqual(3, code)
        self.assertEqual("INSTALL_INIT_REFUSED reason=INSTALL_PROPERTIES_INVALID\n", output)
        self.assertEqual(outside.read_bytes(), outside.read_bytes())

    def test_invalid_schema_is_a_usage_error(self):
        code, output, errors = self.install(dict(self.env, AGENTSMASTER_DB_SCHEMA="AM"))
        self.assertEqual(2, code)
        self.assertEqual("", output)
        self.assertIn("AGENTSMASTER_DB_SCHEMA", errors)

    def test_relative_root_is_a_usage_error(self):
        output, errors = io.StringIO(), io.StringIO()
        code = install_init.main(["--root", "relative"], self.env, out=output, err=errors)
        self.assertEqual(2, code)
        self.assertIn("INSTALL_INIT_ROOT_NOT_ABSOLUTE", errors.getvalue())

    @unittest.skipUnless(POSIX, "POSIX permissions are not meaningful on Windows")
    def test_private_permissions(self):
        self.assertEqual(0, self.install()[0])
        for path in (self.properties, self.marker, self.database, self.auth):
            self.assertEqual(0o600, stat.S_IMODE(path.stat().st_mode), path.name)
        self.assertEqual(0o700, stat.S_IMODE(self.config.stat().st_mode))
        for directory in layout.DATA_DIRS:
            self.assertEqual(0o700, stat.S_IMODE(
                layout.container_path(self.root, directory).stat().st_mode), directory)


class FakeRunner:
    def __init__(self, returncode=0):
        self.returncode = returncode
        self.commands = []

    def __call__(self, command):
        self.commands.append(list(command))
        return type("Completed", (), {"returncode": self.returncode})()


class MigrateTests(unittest.TestCase):
    def setUp(self):
        self.root = temporary_directory(self)
        self.database = self.root / "db.properties"
        self.database.write_text("url=jdbc:postgresql://db:5432/agentsmaster\nusername=am_app\n"
                                 "password=secret\nschema=am\n", encoding="utf-8")

    def options(self, env=None):
        return migrate.parse(["--db-config", str(self.database)], env or {})

    def test_command_is_the_frozen_migrate_contract(self):
        options = migrate.parse(["--db-config", str(self.database), "--expected-from", "0",
                                 "--expected-to", "34", "--java", "/fake/java"],
                                {"AGENTSMASTER_APP_JAR": "/image/app.jar"})
        self.assertEqual([
            "/fake/java",
            "-XX:+ExitOnOutOfMemoryError",
            "-jar",
            "/image/app.jar",
            "--migrate",
            "migrate",
            "--db-config",
            str(self.database),
            "--expected-from",
            "0",
            "--expected-to",
            "34",
        ], migrate.build_command(options))

    def test_versions_and_descriptor_come_from_the_environment(self):
        options = migrate.parse([], {
            "AGENTSMASTER_DB_CONFIG": str(self.database),
            "AGENTSMASTER_MIGRATION_FROM": "33",
            "AGENTSMASTER_RELEASE_EXPECTED_SCHEMA_VERSION": "34",
        })
        self.assertEqual(("33", "34"), (options.expected_from, options.expected_to))
        self.assertEqual(str(self.database), options.db_config)

    def test_success_returns_zero(self):
        runner = FakeRunner(0)
        self.assertEqual(0, migrate.main(["--db-config", str(self.database)], {}, runner=runner,
                                         err=io.StringIO()))
        self.assertEqual(1, len(runner.commands))
        self.assertEqual("--migrate", runner.commands[0][4])

    def test_java_failure_code_is_passed_through(self):
        runner = FakeRunner(7)
        code = migrate.main(["--db-config", str(self.database)], {}, runner=runner,
                            err=io.StringIO())
        self.assertEqual(7, code)

    def test_missing_descriptor_refuses_without_starting_the_jvm(self):
        runner = FakeRunner(0)
        errors = io.StringIO()
        code = migrate.main(["--db-config", str(self.root / "absent.properties")], {},
                            runner=runner, err=errors)
        self.assertEqual(2, code)
        self.assertEqual([], runner.commands)
        self.assertIn("MIGRATE_DB_CONFIG_MISSING", errors.getvalue())

    def test_non_numeric_expected_version_refuses(self):
        runner = FakeRunner(0)
        errors = io.StringIO()
        code = migrate.main(["--db-config", str(self.database), "--expected-to", "latest"], {},
                            runner=runner, err=errors)
        self.assertEqual(2, code)
        self.assertEqual([], runner.commands)
        self.assertIn("MIGRATE_VERSION_INVALID", errors.getvalue())

    def test_unknown_argument_refuses(self):
        runner = FakeRunner(0)
        errors = io.StringIO()
        code = migrate.main(["--db-config", str(self.database), "--repair", "yes"], {},
                            runner=runner, err=errors)
        self.assertEqual(2, code)
        self.assertEqual([], runner.commands)
        self.assertIn("MIGRATE_ARGUMENTS_INVALID", errors.getvalue())

    def test_negative_child_code_becomes_one(self):
        self.assertEqual(1, migrate.run(self.options(), FakeRunner(-9)))


if __name__ == "__main__":
    unittest.main()
