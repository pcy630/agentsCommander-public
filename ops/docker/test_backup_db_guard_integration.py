"""Opt-in PostgreSQL integration tests for the offline-backup database lock.

These tests create and drop only a previously nonexistent, explicitly named test schema in a
Docker container labelled ``agentcommander.test=backup-db-guard-integration``. They never select
an existing container by name and do not touch an existing schema. See the environment variables
below; without all four variables the test is explicitly skipped.
"""
from __future__ import annotations

import json
import os
import re
import subprocess
import time
import unittest
from pathlib import Path

import backup_db_guard
import opsutil
import restore_db_guard

ENVIRONMENT = (
    "AGENTSCOMMANDER_GUARD_IT_CONTAINER",
    "AGENTSCOMMANDER_GUARD_IT_SCHEMA",
    "AGENTSCOMMANDER_GUARD_IT_DATABASE",
    "AGENTSCOMMANDER_GUARD_IT_USER",
)
SCHEMA = re.compile(r"guard_it_[0-9a-f]{16,32}\Z")
IDENTIFIER = re.compile(r"[A-Za-z_][A-Za-z0-9_]{0,62}\Z")
IDENTITY = {"installation.id": "guard-installation", "deployment.id": "guard-deployment",
            "storage.id": "guard-storage", "restore.epoch": "a" * 64, "install.operation": "b" * 64}
OPERATION, REGISTRATION = "c" * 64, "d" * 64
INCARNATION = "12345678-1234-1234-1234-123456789abc"


@unittest.skipUnless(all(os.environ.get(name) for name in ENVIRONMENT),
                     "requires an explicitly labelled isolated test container and new guard_it_ schema")
class PostgreSQLBackupGuardIntegration(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        super().setUpClass()
        cls.container, cls.schema, cls.database, cls.user = [os.environ[name] for name in ENVIRONMENT]
        if not opsutil.is_hex64(cls.container) or not SCHEMA.fullmatch(cls.schema):
            raise RuntimeError("integration test requires a full container ID and a unique guard_it_ schema")
        if not IDENTIFIER.fullmatch(cls.database) or not IDENTIFIER.fullmatch(cls.user):
            raise RuntimeError("integration test database identifiers are invalid")
        try:
            result = subprocess.run(["docker", "inspect", "--type", "container", cls.container],
                                    capture_output=True, text=True, timeout=20, check=True)
            documents = json.loads(result.stdout)
            document = documents[0] if isinstance(documents, list) and len(documents) == 1 else {}
        except (OSError, ValueError, subprocess.SubprocessError) as failure:
            raise RuntimeError("cannot inspect the explicitly supplied test container") from failure
        labels = (document.get("Config") or {}).get("Labels") or {}
        if (document.get("Id") != cls.container or not (document.get("State") or {}).get("Running") or
                labels.get("agentcommander.test") != "backup-db-guard-integration"):
            raise RuntimeError("container is not the explicitly labelled isolated PostgreSQL test container")

        cls._owned_schema = False
        # The name is constrained above before it is interpolated into SQL.
        present = cls.psql("SELECT COUNT(*) FROM pg_namespace WHERE nspname='" + cls.schema + "'")
        if present.stdout.strip() != "0":
            raise RuntimeError("test schema already exists or could not be checked; refusing to overwrite")
        migration = (Path(__file__).resolve().parents[2] / "backend/persistence/src/main/resources/db/migration/"
                     "V32__container_execution_gate.sql").read_text(encoding="utf-8")
        schema = '"' + cls.schema + '"'
        # One transaction guarantees that a failed fixture build does not leave a partial schema.
        seed = f"""
CREATE SCHEMA {schema};
SET search_path TO {schema};
{migration}
CREATE TABLE flyway_schema_history (installed_rank integer NOT NULL, version varchar(50), success boolean NOT NULL);
INSERT INTO flyway_schema_history VALUES (1, '32', true);
CREATE TABLE project (canonical_directory varchar(4096) NOT NULL UNIQUE);
INSERT INTO container_registration(digest,deployment_epoch,app_incarnation,envelope,commit_digest,commit_envelope)
  VALUES ('{REGISTRATION}',1,'{INCARNATION}',decode('01','hex'),'{"e" * 64}',decode('02','hex'));
INSERT INTO container_deployment(id,installation_id,deployment_id,storage_id,restore_epoch,install_operation_id,
  trust_state,key_id,host_ledger_id,deployment_epoch,startup_challenge,app_incarnation,revision,generation,
  registration_state,current_registration,maintenance_operation)
  VALUES (1,'guard-installation','guard-deployment','guard-storage','{"a" * 64}','{"b" * 64}',
    'PINNED','{"f" * 64}','{"1" * 64}',1,'{"2" * 64}','{INCARNATION}',1,1,
    'COMMITTED','{REGISTRATION}','{OPERATION}');
INSERT INTO container_maintenance(operation_id,old_registration_digest,revision,state,coverage,intent_set_hash,frozen_intents)
  VALUES ('{OPERATION}','{REGISTRATION}',1,'ACTIVE','EMPTY','{"3" * 64}',decode('5b5d','hex'));
"""
        cls.psql(seed, single_transaction=True)
        cls._owned_schema = True

    @classmethod
    def psql_argv(cls):
        return ["docker", "exec", "-i", cls.container, "psql", "-X", "-qAt", "-v", "ON_ERROR_STOP=1",
                "--username=" + cls.user, "--dbname=" + cls.database]

    @classmethod
    def psql(cls, sql, *, single_transaction=False, timeout=20):
        # psql requires -c/-f with --single-transaction; -f - reads our SQL from stdin.
        command = cls.psql_argv() + (["--single-transaction", "-f", "-"] if single_transaction else [])
        return subprocess.run(command, input=sql, capture_output=True, text=True, check=True, timeout=timeout)

    @classmethod
    def tearDownClass(cls):
        try:
            if getattr(cls, "_owned_schema", False):
                cls.psql('SET lock_timeout = \'3s\'; DROP SCHEMA "' + cls.schema + '" CASCADE;')
        finally:
            super().tearDownClass()

    def guard(self, expected=32):
        return backup_db_guard.BackupDbGuard(self.container, self.user, self.database, self.schema, IDENTITY,
                                             OPERATION, REGISTRATION, expected_schema_version=expected, timeout=10)

    def test_lock_blocks_competing_update_while_pg_dump_can_read(self):
        rival = None
        try:
            with self.guard() as held:
                held.check()
                rival = subprocess.Popen(self.psql_argv(), stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                         stderr=subprocess.PIPE, text=True)
                competitor = "guard_compete_" + self.schema[len("guard_it_"):]
                rival.stdin.write("SET application_name='" + competitor + "'; SET lock_timeout='10s'; UPDATE \"" + self.schema +
                                  "\".container_deployment SET revision=revision WHERE id=1;\n")
                rival.stdin.close()
                deadline, waiting = time.monotonic() + 6, False
                while time.monotonic() < deadline:
                    observed = self.psql("SELECT COUNT(*) FROM pg_stat_activity WHERE application_name='" +
                                         competitor + "' AND state='active' AND wait_event_type='Lock';", timeout=5)
                    if observed.stdout.strip() == "1":
                        waiting = True
                        break
                    if rival.poll() is not None:
                        break
                    time.sleep(0.1)
                self.assertTrue(waiting, "competing update did not demonstrably wait on a PostgreSQL lock")
                self.assertIsNone(rival.poll(), "a competing update must still be running while the guard is held")
                dump = subprocess.run(["docker", "exec", self.container, "pg_dump", "--schema-only", "--no-owner",
                                       "--schema=" + self.schema, "--username=" + self.user,
                                       "--dbname=" + self.database], capture_output=True, timeout=20, check=True)
                self.assertIn(b"container_deployment", dump.stdout)
                held.check()
            self.assertEqual(rival.wait(timeout=15), 0, "the competing update must finish after release")
        finally:
            if rival is not None:
                if rival.poll() is None:
                    rival.kill()
                    rival.wait(timeout=10)
                if rival.stdout:
                    rival.stdout.close()
                if rival.stderr:
                    rival.stderr.close()

    def test_disconnected_guard_refuses_and_releases_locks(self):
        with self.assertRaises(opsutil.Rejected):
            with self.guard() as held:
                held.process.kill()
                held.process.wait(timeout=10)
                held.check()
        # A lost Docker exec/psql connection must not leave the database row locked forever.
        self.psql("SET lock_timeout='5s'; UPDATE \"" + self.schema +
                  "\".container_deployment SET revision=revision WHERE id=1;", timeout=10)

    def test_real_schema_version_is_required(self):
        with self.assertRaises(opsutil.Rejected):
            with self.guard(expected=31):
                pass
        with self.guard(expected=32) as held:
            held.check()

    def test_real_project_paths_must_be_in_the_retained_data_tree(self):
        table = '"' + self.schema + '".project'
        try:
            self.psql("INSERT INTO " + table + " VALUES ('/tmp/outside-project');")
            with self.assertRaises(opsutil.Rejected):
                with self.guard():
                    pass
            self.psql("DELETE FROM " + table + "; INSERT INTO " + table +
                      " VALUES ('/var/lib/agentsmaster/projects/logs/allowed');")
            with self.guard() as held:
                self.assertEqual(held.snapshot["project_paths"], ["/var/lib/agentsmaster/projects/logs/allowed"])
                held.check()
        finally:
            self.psql("DELETE FROM " + table + ";")

    def test_restore_guard_refuses_existing_objects_without_modifying_them(self):
        database = self.schema + "_restore"
        # Unique test-only database, created inside the already labelled throwaway container.
        present = self.psql("SELECT COUNT(*) FROM pg_database WHERE datname='" + database + "';")
        self.assertEqual(present.stdout.strip(), "0", "refusing an existing database")
        self.psql('CREATE DATABASE "' + database + '";')
        try:
            restore_db_guard.verify_database_empty(self.container, self.user, database)
            target = [argument if not argument.startswith("--dbname=") else "--dbname=" + database
                      for argument in self.psql_argv()]
            def target_sql(sql):
                return subprocess.run(target, input=sql, capture_output=True, text=True, timeout=15, check=True)
            target_sql('CREATE TABLE public.restore_guard_sentinel(value text); '
                       "INSERT INTO public.restore_guard_sentinel VALUES ('must-survive');")
            with self.assertRaises(opsutil.Rejected):
                restore_db_guard.verify_database_empty(self.container, self.user, database)
            self.assertEqual(target_sql("SELECT value FROM public.restore_guard_sentinel;").stdout.strip(),
                             "must-survive")
            target_sql("DROP TABLE public.restore_guard_sentinel;")
            target_sql("CREATE SCHEMA guard_unexpected;")
            with self.assertRaises(opsutil.Rejected):
                restore_db_guard.verify_database_empty(self.container, self.user, database)
            target_sql("DROP SCHEMA guard_unexpected;")
            target_sql("CREATE FUNCTION public.guard_unexpected() RETURNS integer LANGUAGE sql AS 'SELECT 1';")
            with self.assertRaises(opsutil.Rejected):
                restore_db_guard.verify_database_empty(self.container, self.user, database)
            target_sql("DROP FUNCTION public.guard_unexpected();")
            target_sql("CREATE TYPE public.guard_unexpected AS ENUM ('x');")
            with self.assertRaises(opsutil.Rejected):
                restore_db_guard.verify_database_empty(self.container, self.user, database)
            target_sql("DROP TYPE public.guard_unexpected;")
            available = target_sql("SELECT COUNT(*) FROM pg_available_extensions WHERE name='hstore';")
            self.assertEqual(available.stdout.strip(), "1", "isolated PostgreSQL image needs hstore for this test")
            target_sql("CREATE EXTENSION hstore WITH SCHEMA public;")
            with self.assertRaises(opsutil.Rejected):
                restore_db_guard.verify_database_empty(self.container, self.user, database)
            target_sql("DROP EXTENSION hstore;")
            restore_db_guard.verify_database_empty(self.container, self.user, database)
        finally:
            self.psql('DROP DATABASE "' + database + '" WITH (FORCE);')


if __name__ == "__main__":
    unittest.main()
