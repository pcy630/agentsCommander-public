"""Behaviour tests for the host maintenance driver.

Every test runs against a fake daemon and a fake application, so the assertions are about the
host tool's own discipline: what it observes, what it refuses to sign, and which state it
persists before it hands anything to the gate. The fakes below mimic exactly the shapes the
Java side publishes; the real integration is R7's job.
"""

from __future__ import annotations

import json
import tempfile
import unittest
from pathlib import Path

import docker_host
import host_maintenance
import ledger as ledger_module
import protocol

INSTALL = {
    "installation_id": "install-1",
    "deployment_id": "deployment-1",
    "storage_id": "storage-1",
    "restore_epoch": "a" * 64,
    "operation_id": "b" * 64,
}
CONTAINER_ID = "c" * 64
STARTED_AT = "2026-10-25T16:00:00.123456789Z"
INCARNATION = "11111111-2222-3333-4444-555555555555"


def _snake_intent(item):
    """The app renders records as camelCase but hashes the snake_case array it froze."""
    return {
        "intent_id": item.get("intentId", item.get("intent_id")),
        "run_id": item.get("executionId", item.get("run_id")),
        "phase": item["phase"],
        "command_hash": item.get("commandHash", item.get("command_hash")),
    }


class FakeDocker:
    """Records every call so a test can assert the tool never execs into the container."""

    def __init__(self, running=True, status=None, vanish_on_stop=False, fail_stop=False):
        self.calls = []
        self.running = running
        self.status = status or ("running" if running else "exited")
        self.vanish_on_stop = vanish_on_stop
        self.fail_stop = fail_stop
        self.container_id = CONTAINER_ID
        self.started_at = STARTED_AT

    def inspect(self, container):
        self.calls.append(("inspect", container))
        if self.vanish_on_stop and not self.running:
            return None
        return docker_host.Observation(self.container_id, self.started_at, self.running,
                                       self.status, 0, "agentscommander:test", "app", 42 if self.running else 0)

    def stop(self, container, grace=30):
        self.calls.append(("stop", container, grace))
        if self.fail_stop:
            raise docker_host.Rejected("DOCKER_STOP_FAILED simulated")
        self.running = False
        self.status = "exited"
        return container

    def engine_id(self):
        self.calls.append(("engine",))
        return "engine-1"


class FakeApp:
    """The smallest thing that answers like `ContainerControlMaintenance`."""

    def __init__(self, evidence_root, intents=None, generation=0):
        self.evidence_root = Path(evidence_root)
        self.epoch = 1
        self.startup_challenge = "d" * 64
        self.incarnation = INCARNATION
        self.revision = 1
        self.generation = generation
        self.trust_state = "UNBOUND"
        self.registration_state = "UNREGISTERED"
        self.current = None
        self.envelopes = {}
        self.accepted = set()
        self.intents = intents or []
        self.maintenance = None
        self.old_registration_digest = None

    def challenge_payload(self):
        return {
            "installationId": INSTALL["installation_id"],
            "deploymentId": INSTALL["deployment_id"],
            "storageId": INSTALL["storage_id"],
            "restoreEpoch": INSTALL["restore_epoch"],
            "deploymentEpoch": self.epoch,
            "startupChallenge": self.startup_challenge,
            "appIncarnation": self.incarnation,
            "revision": self.revision,
            "generation": self.generation,
            "trustState": self.trust_state,
            "keyId": None,
            "hostLedgerId": None,
        }

    def invoke(self, command, *extra):
        options = dict(zip(extra[::2], extra[1::2]))
        if command == "challenge":
            return {"result": "OK", "command": command, "data": self.challenge_payload()}
        if command == "accept":
            return {"result": "OK", "command": command, "data": self.accept(options["--evidence"])}
        if command == "status":
            return {"result": "OK", "command": command, "data": {
                "identitySource": "DB_SNAPSHOT", "binding": self.challenge_payload(),
                "registrationState": self.registration_state, "registrationDigest": self.current,
                "maintenanceOperation": self.maintenance["operation_id"] if self.maintenance else None,
                "maintenanceState": self.maintenance["state"] if self.maintenance else None,
                "receipts": [], "nextReceiptAfter": None}}
        if command in ("maintenance-begin", "maintenance-snapshot"):
            self.old_registration_digest = options["--old-registration"]
            # `beginMaintenance` retries an operation it already holds and otherwise requires the
            # deployment to be free: a live hold makes every other operation "another maintenance
            # active". Without this the fake would hide exactly the real-host failure below.
            if self.maintenance is not None and self.maintenance["state"] != "COMPLETED":
                protocol.require(self.maintenance["operation_id"] == options["--operation"],
                                 "another maintenance active")
            if self.maintenance is None:
                self.maintenance = {"operation_id": options["--operation"], "state": "ACTIVE",
                                    "revision": self.revision + 1}
                self.revision += 1
            return {"result": "OK", "command": command, "data": {
                "operationId": self.maintenance["operation_id"],
                "oldRegistrationDigest": self.old_registration_digest,
                "oldRegistration": self.envelopes[self.old_registration_digest],
                "revision": self.maintenance["revision"],
                "state": self.maintenance["state"],
                "coverage": "EMPTY" if not self.intents else "NONEMPTY",
                "intentSetHash": protocol.intent_hash([_snake_intent(item) for item in self.intents]),
                "intents": self.intents}}
        raise AssertionError("unexpected control command " + command)

    def accept(self, message_digest):
        # `JdbcContainerExecutionGate` answers ALREADY_ACCEPTED for an envelope it already holds
        # and writes nothing; the fake must not pretend a replay is a fresh transition.
        if message_digest in self.accepted:
            return {"result": "ALREADY_ACCEPTED", "digest": message_digest,
                    "challenge": self.challenge_payload(), "receipt": None}
        envelope = json.loads((self.evidence_root / (message_digest + ".json")).read_text(encoding="ascii"))
        payload = envelope["payload"]
        assert protocol.digest(payload) == message_digest
        self.envelopes[message_digest] = envelope
        self.accepted.add(message_digest)
        if payload["type"] == "registration":
            self.trust_state = "PINNED"
            self.current = message_digest
            self.registration_state = "PENDING"
            return {"result": "PENDING", "digest": message_digest,
                    "challenge": self.challenge_payload(), "receipt": None}
        if payload["type"] == "registration-commit":
            self.registration_state = "COMMITTED"
            if payload["maintenance_mode"] == "RECOVERY":
                self.maintenance["state"] = "COMPLETED"
            return {"result": "COMMITTED", "digest": message_digest,
                    "challenge": self.challenge_payload(), "receipt": None}
        if payload["type"] == "recovery-proof":
            self.maintenance["state"] = "PROOF_CONSUMED_AWAITING_REGISTRATION"
            self.generation = payload["generation"]
            self.epoch += 1
            self.current = None
            self.registration_state = "UNREGISTERED"
            return {"result": "CONSUMED", "digest": message_digest,
                    "challenge": self.challenge_payload(),
                    "receipt": {"proofId": payload["proof_id"], "proofDigest": message_digest}}
        raise AssertionError("unexpected evidence type " + payload["type"])


class Harness(unittest.TestCase):
    def setUp(self):
        self.scratch = tempfile.TemporaryDirectory()
        self.root = Path(self.scratch.name)
        self.evidence = self.root / "evidence"
        self.evidence.mkdir()
        self.install_config = self.root / "install.properties"
        self.install_config.write_text("\n".join([
            "installation.id=" + INSTALL["installation_id"],
            "deployment.id=" + INSTALL["deployment_id"],
            "storage.id=" + INSTALL["storage_id"],
            "restore.epoch=" + INSTALL["restore_epoch"],
            "install.operation=" + INSTALL["operation_id"],
            "",
        ]), encoding="utf-8")
        self.emitted = []
        self._original_emit = host_maintenance.emit
        host_maintenance.emit = self.emitted.append

    def tearDown(self):
        host_maintenance.emit = self._original_emit
        self.scratch.cleanup()

    def tool(self, docker=None, app=None):
        docker = docker or FakeDocker()
        app = app or FakeApp(self.evidence)
        return host_maintenance.HostTool(self.root / "ledger", docker=docker,
                                         control_factory=lambda container: app), app

    def keygen(self):
        tool, app = self.tool()
        tool.keygen(self.install_config, self.evidence)
        return tool, app

    def registered(self, intents=None):
        tool, app = self.keygen()
        tool.register("app", self.evidence)
        if intents is not None:
            app.intents = intents
        return tool, app, list(app.envelopes)[0]

    def last(self):
        self.assertTrue(self.emitted, "the command emitted nothing")
        return self.emitted[-1]


class Keygen(Harness):
    def test_creates_key_ledger_and_evidence_directory(self):
        tool, _ = self.keygen()
        self.assertTrue((self.root / "ledger" / "ledger.json").is_file())
        self.assertTrue((self.root / "ledger" / "keys" / "signing.key.pem").is_file())
        body = self.last()
        self.assertEqual(body["result"], "OK")
        self.assertEqual(len(body["key_id"]), 64)

    def test_refuses_a_second_keygen(self):
        self.keygen()
        tool, _ = self.tool()
        with self.assertRaises(protocol.Rejected):
            tool.keygen(self.install_config, self.evidence)


class Registration(Harness):
    def test_two_phase_registration_commits(self):
        tool, app, digest = self.registered()
        body = self.last()
        self.assertEqual(body["state"], "COMMITTED")
        self.assertEqual(body["registration_digest"], digest)
        record = tool.ledger.load()["registrations"][0]
        self.assertEqual(record["state"], "COMMITTED")
        self.assertEqual(record["app_incarnation"], INCARNATION)
        payload = app.envelopes[digest]["payload"]
        self.assertEqual(payload["container_id"], CONTAINER_ID)
        self.assertEqual(payload["started_at"], STARTED_AT)
        self.assertEqual(payload["maintenance_mode"], "NONE")

    def test_the_commit_carries_the_proposal_digest(self):
        tool, app, digest = self.registered()
        commit_digest = self.last()["commit_digest"]
        commit = app.envelopes[commit_digest]["payload"]
        self.assertEqual(commit["type"], "registration-commit")
        self.assertEqual(commit["registration_digest"], digest)

    def test_a_repeat_is_idempotent(self):
        tool, app, digest = self.registered()
        tool.register("app", self.evidence)
        self.assertEqual(self.last()["state"], "ALREADY_COMMITTED")
        self.assertEqual(len(tool.ledger.load()["registrations"]), 1)

    def test_a_restarted_container_registers_again(self):
        tool, app, first = self.registered()
        app.incarnation = "99999999-8888-7777-6666-555555555555"
        app.epoch = 2
        tool.docker.started_at = "2026-10-25T17:30:00.000000000Z"
        tool.register("app", self.evidence)
        self.assertEqual(self.last()["state"], "COMMITTED")
        self.assertNotEqual(self.last()["registration_digest"], first)
        self.assertEqual(len(tool.ledger.load()["registrations"]), 2)

    def test_a_stopped_container_is_refused(self):
        tool, app = self.keygen()
        tool.docker.running = False
        with self.assertRaises(protocol.Rejected):
            tool.register("app", self.evidence)

    def test_a_missing_container_is_refused(self):
        tool, app = self.keygen()
        tool.docker.vanish_on_stop = True
        tool.docker.running = False
        with self.assertRaises(protocol.Rejected):
            tool.register("app", self.evidence)

    def test_a_challenge_from_another_installation_is_refused(self):
        tool, app = self.keygen()
        app.epoch = 1
        app.installation_override = True
        original = app.challenge_payload

        def wrong():
            payload = original()
            payload["installationId"] = "another-install"
            return payload

        app.challenge_payload = wrong
        with self.assertRaises(protocol.Rejected):
            tool.register("app", self.evidence)

    def test_recovery_registration_carries_the_consumed_hold(self):
        tool, app, digest = self.registered()
        app.maintenance = {"operation_id": "e" * 64, "state": "PROOF_CONSUMED_AWAITING_REGISTRATION",
                           "revision": 2}
        app.epoch = 2
        app.incarnation = "99999999-8888-7777-6666-555555555555"
        tool.docker.started_at = "2026-10-25T17:30:00.000000000Z"
        tool.register("app", self.evidence, recovery={"operation_id": "e" * 64,
                                                      "consumed_proof_digest": "f" * 64,
                                                      "consumed_generation": 1})
        payload = app.envelopes[self.last()["registration_digest"]]["payload"]
        self.assertEqual(payload["maintenance_mode"], "RECOVERY")
        self.assertEqual(payload["operation_id"], "e" * 64)
        self.assertEqual(payload["consumed_generation"], 1)
        self.assertEqual(app.maintenance["state"], "COMPLETED")


class MaintenanceAndStop(Harness):
    def test_empty_set_is_signed_and_never_treated_as_a_wildcard(self):
        tool, app, digest = self.registered(intents=[])
        tool.maint_begin("app", "e" * 64)
        body = self.last()
        self.assertEqual(body["coverage"], "EMPTY")
        self.assertEqual(body["frozen_intents"], 0)
        tool.stop_and_certify("app", "e" * 64, self.evidence)
        certificate = json.loads((self.evidence / (self.last()["certificate_digest"] + ".json")).read_text())
        self.assertEqual(certificate["payload"]["coverage"], "EMPTY")
        self.assertEqual(certificate["payload"]["old_intent_set_hash"], protocol.intent_hash([]))

    def test_reserved_members_survive_the_frozen_set(self):
        intents = [{"intentId": "1" * 64, "executionId": "run-1", "phase": "RESERVED", "commandHash": None},
                   {"intentId": "2" * 64, "executionId": "run-2", "phase": "UNCERTAIN", "commandHash": "3" * 64}]
        tool, app, digest = self.registered(intents=intents)
        tool.maint_begin("app", "e" * 64)
        body = self.last()
        self.assertEqual(body["coverage"], "NONEMPTY")
        self.assertEqual(body["frozen_intents"], 2)
        self.assertEqual(body["phases"], ["RESERVED", "UNCERTAIN"])
        record = tool.ledger.operation(tool.ledger.load(), "e" * 64)
        self.assertEqual(record["intents"][0]["command_hash"], None)
        self.assertEqual(record["intents"][1]["command_hash"], "3" * 64)

    def test_a_tampered_snapshot_is_refused(self):
        tool, app, digest = self.registered(intents=[])
        app.invoke = app.invoke

        original = app.invoke

        def lying(command, *extra):
            body = original(command, *extra)
            if command == "maintenance-begin":
                body["data"]["intentSetHash"] = "0" * 64
            return body

        app.invoke = lying
        with self.assertRaises(protocol.Rejected):
            tool.maint_begin("app", "e" * 64)

    def test_certificate_binds_the_recorded_registration(self):
        tool, app, digest = self.registered(intents=[])
        tool.maint_begin("app", "e" * 64)
        tool.stop_and_certify("app", "e" * 64, self.evidence)
        body = self.last()
        certificate = json.loads((self.evidence / (body["certificate_digest"] + ".json")).read_text())
        payload = certificate["payload"]
        registration = app.envelopes[digest]["payload"]
        self.assertEqual(payload["type"], "stop-certificate")
        self.assertEqual(payload["old_container_id"], registration["container_id"])
        self.assertEqual(payload["old_started_at"], registration["started_at"])
        self.assertEqual(payload["old_app_incarnation"], registration["app_incarnation"])
        self.assertEqual(payload["old_deployment_epoch"], registration["deployment_epoch"])
        self.assertEqual(payload["old_registration_digest"], digest)
        self.assertEqual(payload["maintenance_revision"], 2)
        # A stop certificate deliberately carries no continuity digest; only a controlled fence does.
        self.assertNotIn("continuity_digest", payload)
        protocol.validate(payload)

    def test_the_stop_path_never_execs_into_the_container(self):
        tool, app, digest = self.registered(intents=[])
        tool.maint_begin("app", "e" * 64)
        tool.stop_and_certify("app", "e" * 64, self.evidence)
        verbs = {call[0] for call in tool.docker.calls}
        self.assertNotIn("exec", verbs)
        self.assertIn("stop", verbs)

    def test_a_vanished_container_is_never_called_stopped(self):
        tool, app, digest = self.registered(intents=[])
        tool.maint_begin("app", "e" * 64)
        tool.docker.vanish_on_stop = True
        with self.assertRaises(protocol.Rejected) as refused:
            tool.stop_and_certify("app", "e" * 64, self.evidence)
        self.assertIn("STOP_TARGET", str(refused.exception))
        self.assertIsNone(tool.ledger.operation(tool.ledger.load(), "e" * 64)["certificate_digest"])

    def test_a_restarted_container_is_refused(self):
        tool, app, digest = self.registered(intents=[])
        tool.maint_begin("app", "e" * 64)
        tool.docker.started_at = "2026-10-25T17:00:00.000000000Z"
        with self.assertRaises(protocol.Rejected):
            tool.stop_and_certify("app", "e" * 64, self.evidence)

    def test_an_already_stopped_container_is_refused(self):
        tool, app, digest = self.registered(intents=[])
        tool.maint_begin("app", "e" * 64)
        tool.docker.running = False
        tool.docker.status = "exited"
        with self.assertRaises(protocol.Rejected) as refused:
            tool.stop_and_certify("app", "e" * 64, self.evidence)
        self.assertIn("WAS_NOT_RUNNING", str(refused.exception))

    def test_a_crash_after_the_stop_resumes_from_the_recorded_observation(self):
        tool, app, digest = self.registered(intents=[])
        tool.maint_begin("app", "e" * 64)
        tool.docker.fail_stop = True
        with self.assertRaises(protocol.Rejected):
            tool.stop_and_certify("app", "e" * 64, self.evidence)
        record = tool.ledger.operation(tool.ledger.load(), "e" * 64)
        self.assertIsNotNone(record["before_observation"])
        self.assertIsNone(record["certificate_digest"])
        tool.docker.fail_stop = False
        tool.docker.running = False
        tool.docker.status = "exited"
        tool.stop_and_certify("app", "e" * 64, self.evidence)
        self.assertEqual(self.last()["state"], "CERTIFIED")

    def test_certifying_twice_is_idempotent(self):
        tool, app, digest = self.registered(intents=[])
        tool.maint_begin("app", "e" * 64)
        tool.stop_and_certify("app", "e" * 64, self.evidence)
        first = self.last()["certificate_digest"]
        tool.stop_and_certify("app", "e" * 64, self.evidence)
        self.assertEqual(self.last()["state"], "ALREADY_CERTIFIED")
        self.assertEqual(self.last()["certificate_digest"], first)


class Recovery(Harness):
    def prepared(self, intents=None):
        tool, app, digest = self.registered(intents=intents or [])
        tool.maint_begin("app", "e" * 64)
        tool.stop_and_certify("app", "e" * 64, self.evidence)
        return tool, app, digest

    def test_recovery_proof_binds_certificate_frozen_set_and_target(self):
        tool, app, digest = self.prepared()
        certificate_digest = tool.ledger.operation(tool.ledger.load(), "e" * 64)["certificate_digest"]
        app.epoch = 2
        app.startup_challenge = "8" * 64
        app.incarnation = "99999999-8888-7777-6666-555555555555"
        app.revision = 5
        tool.recover("app", "e" * 64, self.evidence)
        body = self.last()
        self.assertEqual(body["state"], "CONSUMED")
        proof = json.loads((self.evidence / (body["proof_digest"] + ".json")).read_text())["payload"]
        self.assertEqual(proof["type"], "recovery-proof")
        self.assertEqual(proof["action"], "interrupt-exact-intents")
        self.assertEqual(proof["certificate_digest"], certificate_digest)
        self.assertEqual(proof["old_registration_digest"], digest)
        self.assertEqual(proof["old_intent_set_hash"], protocol.intent_hash([]))
        self.assertEqual(proof["coverage"], "EMPTY")
        self.assertEqual(proof["generation"], 1)
        self.assertEqual(proof["target_deployment_epoch"], 2)
        self.assertEqual(proof["target_startup_challenge"], "8" * 64)
        self.assertEqual(proof["target_app_incarnation"], "99999999-8888-7777-6666-555555555555")
        self.assertEqual(proof["target_revision"], 5)
        self.assertEqual(proof["maintenance_revision"], 2)
        protocol.validate(proof)

    def test_recovery_is_refused_before_the_certificate_exists(self):
        tool, app, digest = self.registered(intents=[])
        tool.maint_begin("app", "e" * 64)
        with self.assertRaises(protocol.Rejected):
            tool.recover("app", "e" * 64, self.evidence)

    def test_recovery_is_idempotent_after_consumption(self):
        tool, app, digest = self.prepared()
        tool.recover("app", "e" * 64, self.evidence)
        first = self.last()
        tool.recover("app", "e" * 64, self.evidence)
        self.assertEqual(self.last()["state"], "ALREADY_CONSUMED")
        self.assertEqual(self.last()["proof_digest"], first["proof_digest"])

    def test_the_whole_chain_leaves_the_queue_for_an_explicit_resume(self):
        tool, app, digest = self.prepared(intents=[
            {"intentId": "1" * 64, "executionId": "run-1", "phase": "RESERVED", "commandHash": None}])
        tool.recover("app", "e" * 64, self.evidence)
        self.assertEqual(app.maintenance["state"], "PROOF_CONSUMED_AWAITING_REGISTRATION")
        self.assertEqual(app.registration_state, "UNREGISTERED")
        app.epoch = 2
        app.incarnation = "99999999-8888-7777-6666-555555555555"
        # Recovery registration targets the replacement container, never the stopped original.
        tool.docker.container_id = "f" * 64
        tool.docker.running = True
        tool.docker.status = "running"
        tool.docker.started_at = "2026-10-25T17:30:00.000000000Z"
        tool.register("app", self.evidence, recovery={"operation_id": "e" * 64,
                                                      "consumed_proof_digest": self.last_proof(tool),
                                                      "consumed_generation": 1})
        self.assertEqual(app.maintenance["state"], "COMPLETED")
        self.assertEqual(app.registration_state, "COMMITTED")

    @staticmethod
    def last_proof(tool):
        for record in tool.ledger.load()["operations"]:
            if record["operation_id"] == "e" * 64:
                return record["proof_digest"]
        raise AssertionError("no proof recorded")


class RegistrationReplay(Harness):
    """`register --recovery` re-run with the same proof is a resume, not a second claim.

    The R7 session rehearsal proved this matters: the host refused the replay before it ever
    reached the gate, so a crash between "the gate committed" and "the ledger recorded it"
    left a hold that no retry could ever complete.
    """

    OPERATION = "e" * 64

    def awaiting_registration(self):
        """The exact R7 order: certify, replace, consume the proof, stop before registering."""
        tool, app, digest = self.registered(intents=[])
        tool.maint_begin("app", self.OPERATION)
        tool.stop_and_certify("app", self.OPERATION, self.evidence)
        tool.recover("app", self.OPERATION, self.evidence)
        recovery = {"operation_id": self.OPERATION,
                    "consumed_proof_digest": self.last()["proof_digest"],
                    "consumed_generation": self.last()["generation"]}
        tool.docker.container_id = "f" * 64
        tool.docker.running = True
        tool.docker.status = "running"
        tool.docker.started_at = "2026-10-25T18:30:00.000000000Z"
        app.epoch = 2
        app.incarnation = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"
        return tool, app, recovery

    def test_the_same_recovery_registration_is_accepted_again_and_changes_nothing(self):
        tool, app, recovery = self.awaiting_registration()
        tool.register("app", self.evidence, recovery=recovery)
        first = self.last()
        self.assertEqual(first["state"], "COMMITTED")
        ledger_before = tool.ledger.load()

        tool.register("app", self.evidence, recovery=recovery)
        replay = self.last()
        self.assertEqual(replay["registration_digest"], first["registration_digest"])
        self.assertEqual(replay["state"], "ALREADY_ACCEPTED")
        # Not one byte of the recorded claim may move: the environment is already registered.
        self.assertEqual(tool.ledger.load(), ledger_before)

    def test_a_crash_after_the_gate_committed_still_completes_on_retry(self):
        tool, app, recovery = self.awaiting_registration()
        persisted = tool.ledger.mutate

        def crash_before_the_finish(state_change):
            def guarded(state):
                result = state_change(state)
                if any(record["state"] == "COMMITTED" and record["maintenance_mode"] == "RECOVERY"
                       for record in state["registrations"]):
                    # The gate already holds the registration; the ledger write never landed.
                    raise RuntimeError("simulated crash between the gate commit and the ledger")
                return result

            return persisted(guarded)

        tool.ledger.mutate = crash_before_the_finish
        with self.assertRaises(RuntimeError):
            tool.register("app", self.evidence, recovery=recovery)
        tool.ledger.mutate = persisted

        interrupted = [record for record in tool.ledger.load()["registrations"]
                       if record["maintenance_mode"] == "RECOVERY"]
        self.assertEqual(len(interrupted), 1)
        self.assertEqual(interrupted[0]["state"], "PROPOSED")
        self.assertIsNone(interrupted[0]["commit_digest"])
        self.assertEqual(app.registration_state, "COMMITTED")

        tool.register("app", self.evidence, recovery=recovery)
        self.assertEqual(self.last()["state"], "ALREADY_ACCEPTED")
        self.assertEqual(self.last()["registration_digest"], interrupted[0]["digest"])
        finished = [record for record in tool.ledger.load()["registrations"]
                    if record["maintenance_mode"] == "RECOVERY"]
        self.assertEqual(len(finished), 1)
        self.assertEqual(finished[0]["state"], "COMMITTED")
        self.assertIsNotNone(finished[0]["commit_digest"])
        self.assertEqual(app.maintenance["state"], "COMPLETED")
        # The recovery chain is mended: the next maint-begin targets the recovered environment.
        self.assertEqual(tool.ledger.latest_registration(tool.ledger.load())["digest"],
                         interrupted[0]["digest"])


class MaintenanceEntry(Harness):
    """What has to be true *before* the gate is asked to freeze anything."""

    NEW_START = "2026-10-25T18:00:00.000000000Z"

    def test_a_refused_freeze_leaves_no_hold_behind(self):
        # Found on a real host: the gate was frozen first and validated second, so one refusal made
        # every later maintenance answer "another maintenance active" with nothing left to finish.
        tool, app, digest = self.registered(intents=[])
        tool.docker.container_id = "f" * 64
        with self.assertRaises(protocol.Rejected) as refused:
            tool.maint_begin("app", "e" * 64)
        self.assertIn("OLD_CONTAINER_REPLACED", str(refused.exception))
        self.assertIsNone(app.maintenance, "the gate was frozen for an environment that was refused")
        self.assertIsNone(tool.ledger.operation(tool.ledger.load(), "e" * 64))

        tool.docker.container_id = CONTAINER_ID
        # The operator's next run gets a fresh random operation id, so this is what must work.
        tool.maint_begin("app", "d" * 64)
        self.assertEqual(self.last()["operation_id"], "d" * 64)
        self.assertEqual(app.maintenance["operation_id"], "d" * 64)
        self.assertEqual(app.maintenance["state"], "ACTIVE")
        self.assertEqual(self.last()["recovery_path"], "stop")

    def test_one_maintenance_at_a_time_is_still_enforced(self):
        tool, app, digest = self.registered(intents=[])
        tool.maint_begin("app", "e" * 64)
        with self.assertRaises(protocol.Rejected) as refused:
            tool.maint_begin("app", "d" * 64)
        self.assertIn("another maintenance active", str(refused.exception))
        self.assertIsNone(tool.ledger.operation(tool.ledger.load(), "d" * 64))
        self.assertEqual(tool.ledger.operation(tool.ledger.load(), "e" * 64)["state"], "ACTIVE")

    def test_a_stopped_container_cannot_be_frozen(self):
        tool, app, digest = self.registered(intents=[])
        tool.docker.running = False
        tool.docker.status = "exited"
        with self.assertRaises(protocol.Rejected) as refused:
            tool.maint_begin("app", "e" * 64)
        self.assertIn("OLD_CONTAINER_NOT_RUNNING", str(refused.exception))
        self.assertIsNone(app.maintenance)

    def test_a_restart_before_the_freeze_opens_the_fence_path(self):
        # An unplanned PID 1 death that nobody had frozen yet: the documented recovery is to let the
        # container come back and fence it. That only works if the freeze taken after the restart
        # still names the registered start time.
        tool, app, digest = self.registered(intents=[])
        tool.docker.started_at = self.NEW_START
        tool.maint_begin("app", "e" * 64)
        self.assertEqual(self.last()["recovery_path"], "fence")

        live = self.root / "live.json"
        live.write_text(json.dumps({"incarnation": "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"}),
                        encoding="utf-8")
        tool.stop_and_certify("app", "e" * 64, self.evidence, mode="fence", live_identity=str(live))
        self.assertEqual(self.last()["evidence_mode"], "running-current")

    def test_the_stop_path_stays_shut_after_a_restart_before_the_freeze(self):
        tool, app, digest = self.registered(intents=[])
        tool.docker.started_at = self.NEW_START
        tool.maint_begin("app", "e" * 64)
        with self.assertRaises(protocol.Rejected) as refused:
            tool.stop_and_certify("app", "e" * 64, self.evidence, mode="stop")
        self.assertIn("STOP_TARGET_RESTARTED", str(refused.exception))


class ControlledFence(Harness):
    """The same-id restart case: the container came back, the registered incarnation did not."""

    NEW_START = "2026-10-25T18:00:00.000000000Z"

    def restored(self):
        tool, app, digest = self.registered(intents=[])
        tool.maint_begin("app", "e" * 64)
        return tool, app, digest

    def live_identity(self, incarnation):
        path = self.root / "live.json"
        path.write_text(json.dumps({"incarnation": incarnation}), encoding="utf-8")
        return str(path)

    def test_stopped_current_fence_signs_a_certificate_without_an_incarnation(self):
        tool, app, digest = self.restored()
        tool.docker.started_at = self.NEW_START
        tool.docker.running = False
        tool.docker.status = "exited"
        tool.stop_and_certify("app", "e" * 64, self.evidence, mode="fence")
        body = self.last()
        self.assertEqual(body["evidence_mode"], "stopped-current")
        certificate = json.loads((self.evidence / (body["certificate_digest"] + ".json")).read_text())
        payload = certificate["payload"]
        self.assertEqual(payload["type"], "fence-certificate")
        self.assertEqual(payload["validation_policy"], "continuous-daemon-runc-pg-v1")
        self.assertEqual(payload["continuity_digest"], app.envelopes[digest]["payload"]["continuity_digest"])
        self.assertIsNone(payload["fenced_app_incarnation"])
        self.assertEqual(payload["fenced_started_at"], self.NEW_START)
        self.assertNotEqual(payload["old_started_at"], payload["fenced_started_at"])
        protocol.validate(payload)

    def test_running_current_fence_names_the_incarnation_from_the_live_identity(self):
        tool, app, digest = self.restored()
        tool.docker.started_at = self.NEW_START
        new_incarnation = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"
        tool.stop_and_certify("app", "e" * 64, self.evidence, mode="fence",
                              live_identity=self.live_identity(new_incarnation))
        body = self.last()
        self.assertEqual(body["evidence_mode"], "running-current")
        self.assertEqual(body["fenced_app_incarnation"], new_incarnation)
        certificate = json.loads((self.evidence / (body["certificate_digest"] + ".json")).read_text())
        protocol.validate(certificate["payload"])

    def test_a_container_that_never_restarted_cannot_be_fenced(self):
        tool, app, digest = self.restored()
        tool.docker.running = False
        tool.docker.status = "exited"
        with self.assertRaises(protocol.Rejected) as refused:
            tool.stop_and_certify("app", "e" * 64, self.evidence, mode="fence")
        self.assertIn("FENCE_HAS_NO_RESTART", str(refused.exception))

    def test_running_current_needs_the_live_identity(self):
        tool, app, digest = self.restored()
        tool.docker.started_at = self.NEW_START
        with self.assertRaises(protocol.Rejected) as refused:
            tool.stop_and_certify("app", "e" * 64, self.evidence, mode="fence")
        self.assertIn("LIVE_IDENTITY_PATH_REQUIRED", str(refused.exception))

    def test_an_unchanged_incarnation_is_not_a_fence(self):
        tool, app, digest = self.restored()
        tool.docker.started_at = self.NEW_START
        with self.assertRaises(protocol.Rejected) as refused:
            tool.stop_and_certify("app", "e" * 64, self.evidence, mode="fence",
                                  live_identity=self.live_identity(INCARNATION))
        self.assertIn("FENCE_INCARNATION_NOT_CHANGED", str(refused.exception))

    def test_a_replaced_container_is_not_a_fence(self):
        tool, app, digest = self.restored()
        tool.docker.container_id = "9" * 64
        tool.docker.started_at = self.NEW_START
        with self.assertRaises(protocol.Rejected):
            tool.stop_and_certify("app", "e" * 64, self.evidence, mode="fence",
                                  live_identity=self.live_identity("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"))

    def test_the_fence_certificate_can_be_consumed_like_a_stop_certificate(self):
        tool, app, digest = self.restored()
        tool.docker.started_at = self.NEW_START
        tool.docker.running = False
        tool.docker.status = "exited"
        tool.stop_and_certify("app", "e" * 64, self.evidence, mode="fence")
        app.epoch = 2
        app.incarnation = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"
        app.revision = 6
        tool.recover("app", "e" * 64, self.evidence)
        proof = json.loads((self.evidence / (self.last()["proof_digest"] + ".json")).read_text())["payload"]
        self.assertEqual(proof["certificate_digest"], self.emitted[-2]["certificate_digest"])
        protocol.validate(proof)

    def test_a_refused_proposal_does_not_block_the_recovery_registration(self):
        """The exact R7 order: certify the old stop, replace, refuse a fresh registration, recover."""
        tool, app, digest = self.registered(intents=[])
        tool.maint_begin("app", "e" * 64)
        tool.stop_and_certify("app", "e" * 64, self.evidence)
        self.assertEqual(self.last()["state"], "CERTIFIED")

        # The replacement: new container, new start, new incarnation, epoch advanced by startup.
        tool.docker.container_id = "f" * 64
        tool.docker.running = True
        tool.docker.status = "running"
        tool.docker.started_at = "2026-10-25T18:30:00.000000000Z"
        app.epoch = 2
        app.incarnation = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"

        original = app.accept

        def gate_refuses(message_digest):
            payload = json.loads((self.evidence / (message_digest + ".json")).read_text())["payload"]
            if payload["type"] == "registration" and payload["maintenance_mode"] == "NONE":
                raise protocol.Rejected("fresh registration cannot bypass old environment maintenance")
            return original(message_digest)

        app.accept = gate_refuses
        with self.assertRaises(protocol.Rejected):
            tool.register("app", self.evidence)
        states = [record["state"] for record in tool.ledger.load()["registrations"]]
        self.assertEqual(states[-1], "REFUSED")

        app.accept = original
        tool.recover("app", "e" * 64, self.evidence)
        proof, generation = self.last()["proof_digest"], self.last()["generation"]
        tool.register("app", self.evidence, recovery={"operation_id": "e" * 64,
                                                      "consumed_proof_digest": proof,
                                                      "consumed_generation": generation})
        self.assertEqual(self.last()["state"], "COMMITTED")
        self.assertEqual(app.maintenance["state"], "COMPLETED")
    def test_retrying_a_refused_registration_is_allowed(self):
        """The same refusal retried produces the same digest; it must not be reported as a conflict."""
        tool, app, digest = self.registered(intents=[])
        tool.maint_begin("app", "e" * 64)
        tool.stop_and_certify("app", "e" * 64, self.evidence)
        tool.docker.container_id = "f" * 64
        tool.docker.running = True
        tool.docker.status = "running"
        tool.docker.started_at = "2026-10-25T18:30:00.000000000Z"
        app.epoch = 2
        app.incarnation = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"

        original = app.accept

        def gate_refuses(message_digest):
            payload = json.loads((self.evidence / (message_digest + ".json")).read_text())["payload"]
            if payload["maintenance_mode"] == "NONE":
                raise protocol.Rejected("fresh registration cannot bypass old environment maintenance")
            return original(message_digest)

        app.accept = gate_refuses
        for _ in range(2):
            with self.assertRaises(protocol.Rejected) as refused:
                tool.register("app", self.evidence)
            self.assertIn("maintenance", str(refused.exception))
        states = [record["state"] for record in tool.ledger.load()["registrations"]]
        self.assertEqual(states.count("REFUSED"), 1)



class LedgerDiscipline(Harness):
    def test_another_installation_is_never_reused(self):
        tool, app, digest = self.registered()
        state = tool.ledger.load()
        state["installation"] = dict(INSTALL, installation_id="someone-else")
        protocol.publish(tool.ledger.path, state)
        with self.assertRaises(protocol.Rejected):
            tool.ledger.require_installation(tool.ledger.load(), INSTALL)

    def test_the_journal_is_append_only_and_ordered(self):
        tool, app, digest = self.registered()
        lines = self.root / "ledger" / "journal.jsonl"
        self.assertTrue(lines.is_file())
        tool.maint_begin("app", "e" * 64)
        kinds = [json.loads(line)["kind"] for line in lines.read_text().splitlines()]
        self.assertEqual(kinds[0], "keygen")
        self.assertLess(kinds.index("register.begin"), kinds.index("register.proposed"))
        self.assertLess(kinds.index("register.proposed"), kinds.index("register.committed"))
        self.assertIn("maintenance.begin", kinds)

    def test_a_setup_code_is_issued_at_most_once(self):
        tool, app, digest = self.registered()
        tool.issue_setup_code("app")
        self.assertEqual(self.last()["state"], "ATTACH")
        tool.issue_setup_code("app")
        self.assertEqual(self.last()["state"], "ALREADY_ISSUED")
        self.assertEqual(len(tool.ledger.load()["setup_codes"]), 1)

    def test_a_registration_digest_already_on_file_is_returned_not_recorded_again(self):
        tool, app, digest = self.registered()
        stored = json.loads(json.dumps(tool.ledger.registration(tool.ledger.load(), digest)))
        replayed = dict(stored, state="PROPOSED", commit_digest=None,
                        created_at="2000-01-01T00:00:00.000000Z")
        returned = tool.ledger.mutate(lambda current: tool.ledger.record_registration(current, replayed))
        self.assertEqual(returned["state"], "COMMITTED")
        self.assertEqual(tool.ledger.registration(tool.ledger.load(), digest), stored)
        self.assertEqual(len(tool.ledger.load()["registrations"]), 1)

    def test_the_same_digest_with_a_different_claim_is_still_a_conflict(self):
        tool, app, digest = self.registered()
        stored = json.loads(json.dumps(tool.ledger.registration(tool.ledger.load(), digest)))
        for field, value in (("consumed_generation", 1), ("maintenance_mode", "RECOVERY")):
            conflicted = dict(stored, **{field: value})
            with self.assertRaises(protocol.Rejected) as refused:
                tool.ledger.mutate(lambda current: tool.ledger.record_registration(current, conflicted))
            self.assertEqual(str(refused.exception), "registration already recorded")
        self.assertEqual(len(tool.ledger.load()["registrations"]), 1)

    def test_a_second_digest_for_the_same_container_start_is_still_refused(self):
        tool, app, digest = self.registered()
        stored = json.loads(json.dumps(tool.ledger.registration(tool.ledger.load(), digest)))
        other = dict(stored, digest="9" * 64)
        with self.assertRaises(protocol.Rejected) as refused:
            tool.ledger.mutate(lambda current: tool.ledger.record_registration(current, other))
        self.assertIn("another digest", str(refused.exception))
        self.assertEqual(len(tool.ledger.load()["registrations"]), 1)

    def test_verify_ledger_rechecks_every_published_envelope(self):
        tool, app, digest = self.registered()
        tool.verify_ledger(self.evidence)
        self.assertGreaterEqual(self.last()["checked"], 2)


class Cli(unittest.TestCase):
    def test_unknown_command_is_not_silently_accepted(self):
        with self.assertRaises(SystemExit):
            host_maintenance.main(["--root", "ignored", "nonsense"])

    def test_a_refusal_exits_with_two(self):
        with tempfile.TemporaryDirectory() as scratch:
            code = host_maintenance.main(["--root", scratch, "status", "--container", "app"])
        self.assertEqual(code, 2)


if __name__ == "__main__":
    unittest.main()
