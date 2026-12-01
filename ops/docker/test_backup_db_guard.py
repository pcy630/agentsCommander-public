import json
import os
import socket
import stat
import sys
import tempfile
import threading
import time
import unittest
from types import SimpleNamespace
from pathlib import Path
from unittest import mock

import backup_db_guard as guard
import opsutil


IDENTITY = {"installation.id": "installation", "deployment.id": "deployment", "storage.id": "storage",
            "restore.epoch": "a" * 64, "install.operation": "b" * 64}
OPERATION = "c" * 64
REGISTRATION = "d" * 64
DB_ID = "e" * 64
DEPLOYMENT = {"installation_id": "installation", "deployment_id": "deployment", "storage_id": "storage",
              "restore_epoch": "a" * 64, "install_operation_id": "b" * 64, "trust_state": "PINNED",
              "registration_state": "COMMITTED", "current_registration": REGISTRATION,
              "maintenance_operation": OPERATION, "deployment_epoch": 4, "revision": 9,
              "app_incarnation": "app", "generation": 1, "key_id": "f" * 64, "host_ledger_id": "1" * 64}
MAINTENANCE = {"operation_id": OPERATION, "old_registration_digest": REGISTRATION, "state": "ACTIVE",
               "revision": 9, "intent_set_hash": "2" * 64, "coverage": "EMPTY"}


FAKE_PSQL = r'''
import json, sys, time
data = json.loads(sys.argv[1]); mode = sys.argv[2]
count = 0
locked = False
history_locked = False
project_locked = False
for line in sys.stdin:
    if line.startswith('DO $guard$'):
        if line.find('container_deployment') > line.find('container_maintenance'): sys.exit(3)
        locked = 'FOR UPDATE' in line
    if line.startswith('LOCK TABLE ') and 'flyway_schema_history' in line and 'IN SHARE MODE' in line:
        history_locked = True
    if line.startswith('LOCK TABLE ') and '.project IN SHARE MODE' in line:
        project_locked = True
    if line.startswith('SELECT json_build_object('):
        if not locked or not history_locked or not project_locked: sys.exit(4)
        count += 1
        if mode == 'exit': sys.exit(2)
        if mode == 'stall': time.sleep(30)
        if mode == 'drift' and count > 1:
            data['maintenance']['state'] = 'COMPLETED'
        if mode == 'schema_drift' and count > 1:
            data['schema_version'] = 33
        if mode == 'project_drift' and count > 1:
            data['project_paths'] = ['/var/lib/agentsmaster/projects/new']
        print(json.dumps(data), flush=True)
    if line.startswith('\\echo '):
        print(line[6:].strip(), flush=True)
    if line.startswith('COMMIT;'):
        if mode == 'commit_exit': sys.exit(2)
'''


class GuardTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.path = Path(self.temp.name) / "fake_psql.py"
        self.path.write_text(FAKE_PSQL, encoding="utf-8")
        self.data = {"database": "agentsmaster", "deployment": DEPLOYMENT.copy(),
                     "maintenance": MAINTENANCE.copy(), "schema_version": 32, "schema_failed_count": 0,
                     "project_paths": []}

    def make(self, mode="ok", **changes):
        data = self.data | changes
        return guard.BackupDbGuard(DB_ID, "am_app", "agentsmaster", "am", IDENTITY,
                                   OPERATION, REGISTRATION, expected_schema_version=32, timeout=0.7,
                                   _command=[sys.executable, "-u", str(self.path), json.dumps(data), mode])

    def test_holds_session_through_checks_and_commits_on_exit(self):
        with self.make() as held:
            self.assertIsNone(held.process.poll())
            held.check()
            self.assertIsNone(held.process.poll())
        self.assertEqual(held.process.poll(), 0)

    def test_rejects_wrong_instance_or_mismatched_active_hold(self):
        for key, value in (("installation_id", "other"), ("trust_state", "UNBOUND"),
                           ("current_registration", "f" * 64), ("maintenance_operation", "f" * 64)):
            with self.subTest(key=key):
                deployment = DEPLOYMENT | {key: value}
                with self.assertRaises(opsutil.Rejected):
                    with self.make(deployment=deployment):
                        self.fail("invalid deployment admitted")
        with self.assertRaises(opsutil.Rejected):
            with self.make(maintenance=MAINTENANCE | {"state": "COMPLETED"}):
                self.fail("inactive hold admitted")

    def test_rejects_database_mismatch(self):
        with self.assertRaises(opsutil.Rejected):
            with self.make(database="other"):
                pass

    def test_rejects_connection_loss_or_timeout(self):
        for mode in ("exit", "stall"):
            with self.subTest(mode=mode), self.assertRaises(opsutil.Rejected):
                with self.make(mode):
                    pass

    def test_rejects_changed_state_during_backup(self):
        for mode in ("drift", "schema_drift", "project_drift"):
            with self.subTest(mode=mode), self.assertRaises(opsutil.Rejected):
                with self.make(mode) as held:
                    held.check()

    def test_rejects_failed_commit(self):
        with self.assertRaises(opsutil.Rejected):
            with self.make("commit_exit"):
                pass

    def test_missing_database_client_is_a_refusal(self):
        missing = self.make()
        missing.command = [str(Path(self.temp.name) / "does-not-exist")]
        with self.assertRaisesRegex(opsutil.Rejected, "unavailable"):
            with missing:
                pass

    def test_rejects_untrusted_identifiers(self):
        for db_id, user, database, schema in (("db", "am_app", "agentsmaster", "am"),
                (DB_ID, "-x", "agentsmaster", "am"), (DB_ID, "am_app", "agentsmaster", 'am";select 1;--')):
            with self.subTest((db_id, user, database, schema)), self.assertRaises(opsutil.Rejected):
                guard.BackupDbGuard(db_id, user, database, schema, IDENTITY, OPERATION, REGISTRATION,
                                    expected_schema_version=32)

    def test_refuses_forged_schema_version_or_failed_migrations(self):
        for extra in ({"schema_version": 31}, {"schema_version": None}, {"schema_version": 33},
                      {"schema_failed_count": 1}, {"schema_failed_count": None}):
            with self.subTest(extra=extra), self.assertRaises(opsutil.Rejected):
                with self.make(**extra):
                    pass

    def test_invalid_schema_head_is_rejected(self):
        for invalid in (0, -1, True, "32", None, 2_147_483_648):
            with self.subTest(value=invalid), self.assertRaises(opsutil.Rejected):
                guard.BackupDbGuard(DB_ID, "am_app", "agentsmaster", "am", IDENTITY,
                                    OPERATION, REGISTRATION, expected_schema_version=invalid)

    def test_backup_snapshot_rejects_projects_outside_captured_data(self):
        for paths in (None, ["/tmp/project"], ["/var/lib/agentsmaster/logs/p"],
                      ["/var/lib/agentsmaster/projects/p/../other"]):
            with self.subTest(paths=paths), self.assertRaises(opsutil.Rejected):
                with self.make(project_paths=paths):
                    pass


class ProjectPathsTests(unittest.TestCase):
    def test_accepts_empty_and_canonical_paths_inside_retained_data(self):
        for paths in ([], ["/var/lib/agentsmaster/projects/demo"],
                      ["/var/lib/agentsmaster/attachments/目录", "/var/lib/agentsmaster/custom"],
                      ["/var/lib/agentsmaster/projects/logs/p"],
                      ["/var/lib/agentsmaster/projects/helper-sockets/p"]):
            with self.subTest(paths=paths):
                guard.require_project_paths(paths)

    def test_refuses_outside_noncanonical_or_excluded_paths(self):
        for value in (None, "not-a-list", [None], [""], ["/var/lib/agentsmaster"],
                      ["/var/lib/agentsmaster-evil/project"], ["/tmp/project"], ["projects/demo"],
                      ["/var/lib/agentsmaster/projects/../logs"], ["/var/lib/agentsmaster//projects/p"],
                      ["/var/lib/agentsmaster/projects/p/"], ["/var/lib/agentsmaster/projects/./p"],
                      ["/var/lib/agentsmaster/logs"], ["/var/lib/agentsmaster/logs/project"],
                      ["/var/lib/agentsmaster/helper-sockets"], ["/var/lib/agentsmaster/helper-sockets/p"],
                      ["/var/lib/agentsmaster/projects/p\nforged"]):
            with self.subTest(value=value), self.assertRaises(opsutil.Rejected):
                guard.require_project_paths(value)


    def test_refuses_a_project_overlapping_the_cli_runtime_exclusion(self):
        # The archive skips `cli-home/.codex/tmp/arg0`. A project rooted inside it would lose all of
        # its content; a project rooted above it would lose that part — both are refused, exactly
        # like the two always-excluded directories. Nothing else under cli-home is affected.
        prefixes = (("cli-home", ".codex", "tmp", "arg0"),)
        for path in ("/var/lib/agentsmaster/cli-home",
                     "/var/lib/agentsmaster/cli-home/.codex",
                     "/var/lib/agentsmaster/cli-home/.codex/tmp",
                     "/var/lib/agentsmaster/cli-home/.codex/tmp/arg0",
                     "/var/lib/agentsmaster/cli-home/.codex/tmp/arg0/codex-arg0VpOPk8/p"):
            with self.subTest(path=path), self.assertRaises(opsutil.Rejected):
                guard.require_project_paths([path], prefixes)
        for path in ("/var/lib/agentsmaster/cli-home/project",
                     "/var/lib/agentsmaster/cli-home/.codex/tmp/arg0-backup/p",
                     "/var/lib/agentsmaster/cli-home/.codex/tmp/arg0x",
                     "/var/lib/agentsmaster/projects/p/.codex/tmp/arg0"):
            with self.subTest(path=path):
                guard.require_project_paths([path], prefixes)


class DatabaseBindingTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.install = Path(temp.name) / "install"
        (self.install / "config").mkdir(parents=True)
        (self.install / "data").mkdir()
        self.app = "a" * 64
        self.db = "b" * 64
        self.other = "c" * 64
        self.net = "f" * 64
        labels = {"com.docker.compose.project": "demo", "com.docker.compose.service": "app"}
        self.docs = {
            self.app: {"Id": self.app, "Name": "/demo-app-1", "Config": {"Labels": labels},
                       "State": {"Running": False, "Status": "exited"},
                       "Mounts": [{"Type": "bind", "Source": str(self.install / "config"),
                                   "Destination": "/etc/agentsmaster", "RW": False},
                                  {"Type": "bind", "Source": str(self.install / "data"),
                                   "Destination": "/var/lib/agentsmaster", "RW": True}],
                       "NetworkSettings": {"Networks": {"demo_default": {"NetworkID": self.net}}}},
            self.db: {"Id": self.db, "Name": "/demo-db-1", "Config": {"Labels": labels | {
                          "com.docker.compose.service": "db"}},
                      "State": {"Running": True, "Status": "running", "StartedAt": "2026-10-28T00:00:01Z",
                                "Pid": 412}, "RestartCount": 0, "Image": "sha256:" + "e" * 64,
                      "NetworkSettings": {"Networks": {"demo_default": {"NetworkID": self.net,
                                                                          "Aliases": ["demo-db-1", "db"]}}}},
            self.other: {"Id": self.other, "Name": "/demo-gateway-1", "Config": {"Labels": {}},
                         "NetworkSettings": {"Networks": {"demo_default": {"NetworkID": self.net,
                                                                             "Aliases": ["gateway"]}}}},
        }
        self.network = {"Id": self.net, "Name": "demo_default",
                        "Labels": {"com.docker.compose.project": "demo"},
                        "Containers": {self.db: {"Name": "demo-db-1"}, self.other: {"Name": "demo-gateway-1"}}}

    def run_docker(self, args, **kwargs):
        if args == ["docker", "info", "--format", "{{.ID}}"]:
            return 0, b"engine-id\n", b""
        if args[:4] == ["docker", "inspect", "--type", "container"]:
            name = args[4]
            if name == "demo-db-1":
                name = self.db
            if name not in self.docs:
                return 1, b"", b"not found"
            return 0, json.dumps([self.docs[name]]).encode(), b""
        if args[:3] == ["docker", "network", "inspect"] and args[3] == self.net:
            return 0, json.dumps([self.network]).encode(), b""
        return 1, b"", b"unexpected command"

    def binding(self):
        return guard.verify_db_binding(self.app, "demo-db-1", self.install, run=self.run_docker)

    def test_accepts_stopped_app_and_running_database_in_same_compose_network(self):
        observed = self.binding()
        self.assertEqual(observed.container_id, self.db)
        self.assertEqual(observed.engine_id, "engine-id")
        self.assertEqual(observed.network_id, self.net)
        self.assertEqual(observed.pid, 412)

    def test_rejects_different_compose_project_or_service(self):
        self.docs[self.db]["Config"]["Labels"]["com.docker.compose.project"] = "another"
        with self.assertRaises(opsutil.Rejected):
            self.binding()

    def test_rejects_database_not_running_or_wrong_alias(self):
        self.docs[self.db]["State"]["Running"] = False
        with self.assertRaises(opsutil.Rejected):
            self.binding()
        self.docs[self.db]["State"]["Running"] = True
        self.docs[self.db]["NetworkSettings"]["Networks"]["demo_default"]["Aliases"] = ["other"]
        with self.assertRaises(opsutil.Rejected):
            self.binding()

    def test_rejects_duplicate_db_alias_or_uninspectable_peer(self):
        self.docs[self.other]["NetworkSettings"]["Networks"]["demo_default"]["Aliases"] = ["db"]
        with self.assertRaises(opsutil.Rejected):
            self.binding()
        del self.docs[self.other]
        with self.assertRaises(opsutil.Rejected):
            self.binding()

    def test_rejects_different_network_or_running_application(self):
        self.network["Containers"].pop(self.db)
        with self.assertRaises(opsutil.Rejected):
            self.binding()
        self.network["Containers"][self.db] = {"Name": "demo-db-1"}
        self.docs[self.app]["State"]["Running"] = True
        with self.assertRaises(opsutil.Rejected):
            self.binding()

    def test_rejects_extra_network_or_mismatched_network_project(self):
        self.docs[self.app]["NetworkSettings"]["Networks"]["another"] = {"NetworkID": "9" * 64}
        with self.assertRaises(opsutil.Rejected):
            self.binding()
        self.docs[self.app]["NetworkSettings"]["Networks"].pop("another")
        self.network["Labels"]["com.docker.compose.project"] = "other"
        with self.assertRaises(opsutil.Rejected):
            self.binding()

    def test_rejects_engine_change_and_invalid_names(self):
        seen = []
        def changed_engine(args, **kwargs):
            if args == ["docker", "info", "--format", "{{.ID}}"]:
                seen.append(1)
                return 0, (b"first" if len(seen) == 1 else b"second"), b""
            return self.run_docker(args, **kwargs)
        with self.assertRaisesRegex(opsutil.Rejected, "engine changed"):
            guard.verify_db_binding(self.app, "demo-db-1", self.install, run=changed_engine)
        for name in ("-bad", "../db", "db;exit"):
            with self.subTest(name=name), self.assertRaises(opsutil.Rejected):
                guard.verify_db_binding(self.app, name, self.install, run=self.run_docker)

    def test_requires_database_stable_name_and_matching_inspect_name(self):
        with self.assertRaises(opsutil.Rejected):
            guard.verify_db_binding(self.app, self.db, self.install, run=self.run_docker)
        self.docs[self.db]["Name"] = "/other-db-1"
        with self.assertRaises(opsutil.Rejected):
            self.binding()

    def test_refuses_wrong_mounts_or_permissions(self):
        mounts = self.docs[self.app]["Mounts"]
        clone = self.install.parent / "clone"
        (clone / "config").mkdir(parents=True)
        mounts[0]["Source"] = str(clone / "config")
        with self.assertRaises(opsutil.Rejected):
            self.binding()
        mounts[0]["Source"] = str(self.install / "config")
        mounts[0]["RW"] = True
        with self.assertRaises(opsutil.Rejected):
            self.binding()
        mounts[0]["RW"] = False
        mounts[1]["RW"] = False
        with self.assertRaises(opsutil.Rejected):
            self.binding()

    def test_refuses_duplicate_missing_or_non_bind_mounts(self):
        mounts = self.docs[self.app]["Mounts"]
        mounts.append(dict(mounts[0]))
        with self.assertRaises(opsutil.Rejected):
            self.binding()
        mounts.pop()
        mounts[1]["Type"] = "volume"
        with self.assertRaises(opsutil.Rejected):
            self.binding()
        mounts.pop()
        with self.assertRaises(opsutil.Rejected):
            self.binding()

    def test_refuses_nested_mounts_that_are_not_in_the_backup(self):
        self.docs[self.app]["Mounts"].append({"Type": "bind", "Source": str(self.install / "data"),
                "Destination": "/var/lib/agentsmaster/projects/external", "RW": True})
        with self.assertRaises(opsutil.Rejected):
            self.binding()

    def test_refuses_external_persistent_mounts_even_when_read_only(self):
        mounts = self.docs[self.app]["Mounts"]
        for kind, writable in (("bind", True), ("bind", False), ("volume", True), ("volume", False)):
            with self.subTest(kind=kind, writable=writable):
                mounts.append({"Type": kind, "Source": str(self.install / "data"),
                               "Destination": "/external-project", "RW": writable})
                with self.assertRaisesRegex(opsutil.Rejected, "separate backup"):
                    self.binding()
                mounts.pop()

    def test_inbox_probe_allows_only_the_readonly_version_file_on_the_real_database_mount(self):
        database_mount = {"Type": "bind", "Destination": "/var/lib/postgresql/data", "Source": "/installed/db"}
        self.docs[self.db]["Mounts"] = [database_mount]
        name = "demo_pg-capacity-source"
        probe = {"Type": "volume", "RW": False, "Destination": "/run/agentsmaster-pg-volume", "Name": name}
        request = {"Target": probe["Destination"], "ReadOnly": True, "Source": name,
                   "VolumeOptions": {"Subpath": "PG_VERSION", "NoCopy": True}}
        self.docs[self.app]["Mounts"].append(probe)
        self.docs[self.app]["HostConfig"] = {"Mounts": [request]}
        volume = {"Name": name, "Driver": "local", "Options": {"type": "none", "o": "bind", "device": "/installed/db"}}
        original = self.run_docker
        self.run_docker = lambda args, **kw: ((0, json.dumps([volume]).encode(), b"")
            if args == ["docker", "inspect", "--type", "volume", name] else original(args, **kw))
        self.assertEqual(self.binding().container_id, self.db)
        probe["RW"] = True
        with self.assertRaises(opsutil.Rejected):
            self.binding()
        probe["RW"] = False
        request["VolumeOptions"]["Subpath"] = "base"
        with self.assertRaises(opsutil.Rejected):
            self.binding()
        request["VolumeOptions"]["Subpath"] = "PG_VERSION"
        volume["Options"]["device"] = "/elsewhere"
        with self.assertRaises(opsutil.Rejected):
            self.binding()

    def test_allows_nonpersistent_tmpfs_outside_installation(self):
        self.docs[self.app]["Mounts"].append({"Type": "tmpfs", "Source": "",
                                             "Destination": "/tmp", "RW": True})
        self.assertEqual(self.binding().container_id, self.db)


class LocalDaemonTests(unittest.TestCase):
    def setUp(self):
        self.context = "guard-local"
        self.endpoint = "unix:///run/user/1000/docker.sock"
        self.info = {"ID": "engine-123", "Name": "test"}
        self.calls = []

    def run_docker(self, args, **kwargs):
        self.calls.append(args)
        if args == ["docker", "context", "show"]:
            return 0, (self.context + "\n").encode(), b""
        if args == ["docker", "context", "inspect", self.context]:
            return 0, json.dumps([{"Name": self.context, "Endpoints": {"docker": {"Host": self.endpoint}}}]).encode(), b""
        if args == ["docker", "info", "--format", "{{json .}}"]:
            return 0, json.dumps(self.info).encode(), b""
        return 1, b"", b"unexpected command"

    def probe(self, path, timeout):
        self.assertEqual(path, "/run/user/1000/docker.sock")
        return 17, 28, self.info

    def check(self, environment=None, probe=None):
        return guard.verify_local_daemon(run=self.run_docker, environ=environment or {}, _probe=probe or self.probe)

    def test_matching_unix_context_and_socket_is_accepted(self):
        binding = self.check({"DOCKER_CONTEXT": self.context})
        self.assertEqual(binding.context_name, self.context)
        self.assertEqual(binding.endpoint, self.endpoint)
        self.assertEqual(binding.engine_id, "engine-123")
        self.assertEqual((binding.socket_device, binding.socket_inode), (17, 28))
        self.assertEqual(self.check({"DOCKER_HOST": self.endpoint}).endpoint, self.endpoint)

    def test_refuses_remote_context_or_environment_override(self):
        for endpoint in ("tcp://example:2376", "ssh://host", "npipe:////./pipe/docker_engine"):
            with self.subTest(endpoint=endpoint):
                self.endpoint = endpoint
                with self.assertRaises(opsutil.Rejected):
                    self.check()
        self.endpoint = "unix:///run/user/1000/docker.sock"
        for env in ({"DOCKER_HOST": "tcp://remote:2375"}, {"DOCKER_HOST": "ssh://server"},
                    {"DOCKER_CONTEXT": "other"},
                    {"DOCKER_HOST": self.endpoint, "DOCKER_CONTEXT": self.context},
                    {"DOCKER_HOST": "unix:///tmp/other.sock"}):
            with self.subTest(env=env), self.assertRaises(opsutil.Rejected):
                self.check(env)

    def test_rejects_unix_url_with_query_host_or_parent_path(self):
        for endpoint in ("unix://remote/var/run/docker.sock", "unix:///run/../docker.sock",
                         "unix:///run/docker.sock?x=1", "unix:///run/%2edocker.sock", "unix:////run/docker.sock"):
            with self.subTest(endpoint=endpoint):
                self.endpoint = endpoint
                with self.assertRaises(opsutil.Rejected):
                    self.check()

    def test_rejects_a_different_daemon_behind_the_socket(self):
        with self.assertRaises(opsutil.Rejected):
            self.check(probe=lambda path, timeout: (17, 28, {"ID": "different"}))

    def test_rejects_context_or_socket_change_during_check(self):
        counter = []
        def changed_context(args, **kwargs):
            if args == ["docker", "context", "show"]:
                counter.append(1)
                return 0, (b"guard-local\n" if len(counter) == 1 else b"other\n"), b""
            return self.run_docker(args, **kwargs)
        with self.assertRaises(opsutil.Rejected):
            guard.verify_local_daemon(run=changed_context, environ={}, _probe=self.probe)
        counter.clear()
        def changed_socket(path, timeout):
            counter.append(1)
            return 17, len(counter), self.info
        with self.assertRaises(opsutil.Rejected):
            self.check(probe=changed_socket)

    def test_socket_probe_has_an_absolute_deadline_even_if_reads_trickle(self):
        fake_stat = SimpleNamespace(st_mode=stat.S_IFSOCK | 0o600, st_dev=1, st_ino=2)
        response = mock.Mock(status=200)
        def slow_read(*args):
            time.sleep(0.5)
            return b'{"ID":"slow"}'
        response.read.side_effect = slow_read
        connection = mock.Mock()
        connection.getresponse.return_value = response
        with mock.patch.object(guard.os, "lstat", return_value=fake_stat), \
             mock.patch.object(guard, "_UnixHTTPConnection", return_value=connection):
            started = time.monotonic()
            with self.assertRaises(opsutil.Rejected):
                guard._probe_local_socket("/safe/docker.sock", 0.1)
            self.assertLess(time.monotonic() - started, 0.4)

    def test_socket_probe_refuses_http_failure_and_oversize_response(self):
        fake_stat = SimpleNamespace(st_mode=stat.S_IFSOCK | 0o600, st_dev=1, st_ino=2)
        for status, body in ((503, b"unavailable"), (200, b"x" * (guard._MAX_DOCKER_INFO + 1))):
            with self.subTest(status=status), mock.patch.object(guard.os, "lstat", return_value=fake_stat):
                response = mock.Mock(status=status)
                response.read.return_value = body
                connection = mock.Mock()
                connection.getresponse.return_value = response
                with mock.patch.object(guard, "_UnixHTTPConnection", return_value=connection):
                    with self.assertRaises(opsutil.Rejected):
                        guard._probe_local_socket("/safe/docker.sock", 1)


@unittest.skipUnless(os.name == "posix" and hasattr(socket, "AF_UNIX"), "Unix-domain socket check")
class LocalSocketProbeTests(unittest.TestCase):
    def test_real_unix_socket_serves_info_and_reports_identity(self):
        with tempfile.TemporaryDirectory() as scratch:
            path = str(Path(scratch) / "docker.sock")
            listener = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
            listener.bind(path)
            os.chmod(path, 0o600)
            listener.listen(1)
            captured = []
            def server():
                with listener.accept()[0] as client:
                    captured.append(client.recv(4096))
                    body = b'{"ID":"local-test"}'
                    client.sendall(b"HTTP/1.1 200 OK\r\nContent-Length: " + str(len(body)).encode() +
                                   b"\r\nConnection: close\r\n\r\n" + body)
            worker = threading.Thread(target=server, daemon=True)
            worker.start()
            try:
                device, inode, info = guard._probe_local_socket(path, 3)
                self.assertEqual(info["ID"], "local-test")
                self.assertEqual((device, inode), (os.stat(path).st_dev, os.stat(path).st_ino))
                worker.join(3)
                self.assertTrue(captured and captured[0].startswith(b"GET /info HTTP/1.1"))
            finally:
                listener.close()

    def test_regular_file_symlink_and_world_writable_socket_are_refused(self):
        with tempfile.TemporaryDirectory() as scratch:
            path = Path(scratch) / "docker.sock"
            path.write_text("not a socket", encoding="ascii")
            with self.assertRaises(opsutil.Rejected):
                guard._probe_local_socket(str(path), 1)
            path.unlink()
            listener = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
            listener.bind(str(path))
            try:
                os.chmod(path, 0o666)
                with self.assertRaises(opsutil.Rejected):
                    guard._probe_local_socket(str(path), 1)
                os.chmod(path, 0o600)
                link = Path(scratch) / "link.sock"
                link.symlink_to(path)
                with self.assertRaises(opsutil.Rejected):
                    guard._probe_local_socket(str(link), 1)
            finally:
                listener.close()


if __name__ == "__main__":
    unittest.main()
