"""Tests that restoration cannot target an unrelated Docker database."""

import copy
import importlib
import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import opsutil

DB_ID = "b" * 64
IMAGE_ID = "sha256:" + "c" * 64


class RestoreGuardTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.target = Path(self.temp.name) / "restore"
        (self.target / "db").mkdir(parents=True)
        self.db = {"Id": DB_ID, "Name": "/demo-db-1", "Image": IMAGE_ID, "RestartCount": 0,
                   "Config": {"Labels": {"com.docker.compose.project": "demo", "com.docker.compose.service": "db"},
                              "Env": ["PGDATA=/var/lib/postgresql/data"]},
                   "State": {"Running": True, "Status": "running", "StartedAt": "2026-10-28T00:01:02Z", "Pid": 412},
                   "Mounts": [{"Type": "bind", "Source": str((self.target / "db").resolve()),
                               "Destination": "/var/lib/postgresql/data", "RW": True}]}
        self.by_id = None
        self.daemon = None
        self.project_running = [DB_ID]

    def run_docker(self, args, timeout=30):
        if args == ["docker", "info", "--format", "{{.ID}}"]:
            return 0, b"engine-id\n", b""
        if args == ["docker", "ps", "--quiet", "--no-trunc", "--filter",
                    "label=com.docker.compose.project=demo"]:
            return 0, ("\n".join(self.project_running) + "\n").encode(), b""
        if args[:4] == ["docker", "inspect", "--type", "container"]:
            ref = args[4]
            if ref == "demo-db-1":
                return 0, json.dumps([self.db]).encode(), b""
            if ref == DB_ID:
                return 0, json.dumps([self.by_id or self.db]).encode(), b""
        return 1, b"", b"missing"

    def guard(self):
        try:
            module = importlib.import_module("restore_db_guard")
        except ModuleNotFoundError:
            module = None
        self.assertIsNotNone(module, "restore needs a guarded database identity")
        local = self.daemon or module.backup_db_guard.LocalDaemonBinding("default", "unix:///var/run/docker.sock",
                                                                        1, 2, "engine-id")
        with patch.object(module.backup_db_guard, "verify_local_daemon", return_value=local):
            return module.verify_restore_database(self.target, "demo-db-1", project="demo", run=self.run_docker)

    def test_returns_immutable_identity_for_exact_restore_directory(self):
        snapshot = self.guard()
        self.assertEqual(snapshot.container_id, DB_ID)
        self.assertEqual(snapshot.project, "demo")
        self.assertEqual(snapshot.source, str((self.target / "db").resolve()))
        self.assertEqual(snapshot, self.guard())

    def test_rejects_old_data_mount_and_non_bind_or_readonly_mount(self):
        for change in ({"Source": str(self.target.parent / "old" / "db")},
                       {"Type": "volume"}, {"RW": False}):
            with self.subTest(change=change):
                old = copy.deepcopy(self.db)
                self.db["Mounts"][0].update(change)
                with self.assertRaises(opsutil.Rejected):
                    self.guard()
                self.db = old

    def test_refuses_wrong_project_service_or_container_name(self):
        for labels in ({"com.docker.compose.project": "old", "com.docker.compose.service": "db"},
                       {"com.docker.compose.project": "demo", "com.docker.compose.service": "app"}, {}):
            with self.subTest(labels=labels):
                self.db["Config"]["Labels"] = labels
                with self.assertRaises(opsutil.Rejected):
                    self.guard()
        self.db["Config"]["Labels"] = {"com.docker.compose.project": "demo", "com.docker.compose.service": "db"}
        self.db["Name"] = "/other-db-1"
        with self.assertRaises(opsutil.Rejected):
            self.guard()

    def test_refuses_stopped_database_or_untrusted_pgdata(self):
        for changed in ({"Running": False}, {"Status": "exited"}, {"Pid": 0}, {"Pid": True}):
            with self.subTest(changed=changed):
                old = copy.deepcopy(self.db["State"])
                self.db["State"].update(changed)
                with self.assertRaises(opsutil.Rejected):
                    self.guard()
                self.db["State"] = old
        self.db["Config"]["Env"] = ["PGDATA=/other/data"]
        with self.assertRaises(opsutil.Rejected):
            self.guard()

    def test_refuses_conflicting_nested_or_duplicate_database_mount(self):
        for mount in ({"Type": "bind", "Source": "/other", "Destination": "/var/lib/postgresql/data/sub", "RW": True},
                      copy.deepcopy(self.db["Mounts"][0])):
            with self.subTest(mount=mount):
                self.db["Mounts"].append(mount)
                with self.assertRaises(opsutil.Rejected):
                    self.guard()
                self.db["Mounts"].pop()

    def test_refuses_container_replacement_during_inspection(self):
        self.by_id = copy.deepcopy(self.db)
        self.by_id["State"]["StartedAt"] = "2026-10-28T00:02:00Z"
        with self.assertRaises(opsutil.Rejected):
            self.guard()

    def test_refuses_missing_target_database_directory(self):
        (self.target / "db").rmdir()
        with self.assertRaises(opsutil.Rejected):
            self.guard()

    def test_refuses_other_running_project_containers_or_missing_db(self):
        for running in ([DB_ID, "d" * 64], [], ["d" * 64]):
            with self.subTest(running=running):
                self.project_running = running
                with self.assertRaises(opsutil.Rejected):
                    self.guard()

    def test_refuses_an_untrusted_or_changed_docker_socket(self):
        module = importlib.import_module("restore_db_guard")
        local = module.backup_db_guard.LocalDaemonBinding("default", "unix:///var/run/docker.sock", 1, 2, "engine-id")
        changed = module.backup_db_guard.LocalDaemonBinding("default", "unix:///var/run/docker.sock", 1, 3, "engine-id")
        with patch.object(module.backup_db_guard, "verify_local_daemon", side_effect=opsutil.Rejected("remote daemon")):
            with self.assertRaises(opsutil.Rejected):
                module.verify_restore_database(self.target, "demo-db-1", project="demo", run=self.run_docker)
        with patch.object(module.backup_db_guard, "verify_local_daemon", side_effect=[local, changed]):
            with self.assertRaises(opsutil.Rejected):
                module.verify_restore_database(self.target, "demo-db-1", project="demo", run=self.run_docker)

    def test_refuses_invalid_started_time_and_forged_inspection_fields(self):
        for field, value in (("StartedAt", "2026-99-99T00:00:00Z"), ("StartedAt", "0001-01-01T00:00:00Z"),
                             ("Running", 1)):
            with self.subTest(field=field, value=value):
                original = self.db["State"][field]
                self.db["State"][field] = value
                with self.assertRaises(opsutil.Rejected):
                    self.guard()
                self.db["State"][field] = original


class EmptyDatabaseGuardTests(unittest.TestCase):
    def setUp(self):
        self.module = importlib.import_module("restore_db_guard")
        self.commands = []
        self.response = (0, b"empty\n", b"")

    def run_database(self, argv, timeout=30):
        self.commands.append((argv, timeout))
        return self.response

    def verify(self):
        return self.module.verify_database_empty(DB_ID, "am_app", "agentsmaster", run=self.run_database)

    def test_empty_database_is_read_only_and_uses_exact_container(self):
        self.verify()
        self.assertEqual(len(self.commands), 1)
        argv, timeout = self.commands[0]
        self.assertEqual(argv[:4], ["docker", "exec", DB_ID, "psql"])
        self.assertIn("--username=am_app", argv)
        self.assertIn("--dbname=agentsmaster", argv)
        self.assertEqual(timeout, 30)
        sql = argv[argv.index("-c") + 1].lower()
        self.assertTrue(sql.startswith("select "))
        for catalogue in ("pg_namespace", "pg_class", "pg_proc", "pg_type", "pg_extension",
                          "pg_operator", "pg_collation", "pg_event_trigger", "pg_publication",
                          "pg_subscription", "pg_largeobject_metadata"):
            self.assertIn(catalogue, sql)
        for destructive in ("drop ", "truncate ", "delete ", "update ", "insert "):
            self.assertNotIn(destructive, sql)

    def test_nonempty_unreadable_or_malformed_database_refuses(self):
        for response in ((0, b"not_empty\n", b""), (1, b"", b"permission denied"),
                         (0, b"", b""), (0, b"empty\nnot_empty\n", b"")):
            with self.subTest(response=response):
                self.response = response
                with self.assertRaises(opsutil.Rejected):
                    self.verify()

    def test_invalid_database_identifiers_are_refused_without_docker_calls(self):
        for container, user, database in (("short-id", "am_app", "agentsmaster"),
                                          (DB_ID, "-user", "agentsmaster"),
                                          (DB_ID, "am_app", "db;drop")):
            with self.subTest(container=container, user=user, database=database):
                with self.assertRaises(opsutil.Rejected):
                    self.module.verify_database_empty(container, user, database, run=self.run_database)
                self.assertFalse(self.commands)
