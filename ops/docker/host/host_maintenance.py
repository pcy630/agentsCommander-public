"""Host-side registration, maintenance and recovery driver.

This tool never decides whether a workload may execute. It only does what a container host can
do and the application cannot: hold the signing key, observe the daemon, stop the exact old
container, and hand the application a signed statement about what it saw. PostgreSQL decides.

The command surface mirrors `ContainerControlMaintenance` one-for-one and each invocation is
exactly one `docker exec` into the *running* application container, so the control command sees
the real PID 1 identity. Nothing is ever executed inside a stopped container.

Sequence, and why it is this order:

1. `keygen`           — Ed25519 key, host ledger. The public half is provisioned into the app.
2. `register`         — two phase: proposal, then the matching commit.
3. `maint-begin`      — freeze the exact unresolved membership of one committed registration.
4. `stop-and-certify` — observe, stop, observe again, sign only an exact stop.
5. `recover`          — sign the recovery proof and let the gate consume it.
6. `register --recovery` — complete the consumed hold; the queue stays paused until an
   operator resumes it explicitly.
"""

from __future__ import annotations

import argparse
import json
import os
import re
import sys
import time
from pathlib import Path

import docker_host
import ledger as ledger_module
import observation_journal
import protocol

APP_JAR = "/opt/agentsmaster/app/app.jar"
# `docker exec` does not read the image's ENV, so a bare `java` is not guaranteed to resolve.
# The Temurin fallback is the path the image itself bakes in.
JAVA = "/opt/java/openjdk/bin/java"
DEFAULT_DB_CONFIG = "/etc/agentsmaster/db.properties"
DEFAULT_INSTALL_CONFIG = "/etc/agentsmaster/install.properties"
IDENTITY_KEYS = ("installation.id", "deployment.id", "storage.id", "restore.epoch", "install.operation")


# One refusal type across the tool: callers catch `protocol.Rejected`.
Rejected = protocol.Rejected


# --------------------------------------------------------------------- control


class Control:
    """One `--container-control` invocation, parsed as the single bounded JSON line it promises."""

    def __init__(self, container, run=None, binary="docker", jar=APP_JAR,
                 db_config=DEFAULT_DB_CONFIG, install_config=DEFAULT_INSTALL_CONFIG, timeout=120,
                 java=JAVA):
        self.container = container
        self.jar = jar
        self.java = java
        self.db_config = db_config
        self.install_config = install_config
        self.timeout = timeout
        self.binary = binary
        self._run = run or self._default_run

    def _default_run(self, args, timeout=None):
        import subprocess

        try:
            return subprocess.run([self.binary, *args], capture_output=True, text=True,
                                  timeout=timeout or self.timeout, check=False)
        except (OSError, subprocess.TimeoutExpired) as failure:
            raise Rejected("CONTROL_UNAVAILABLE") from failure

    def invoke(self, command, *extra):
        args = ["exec", self.container, self.java, "-jar", self.jar, "--container-control", command,
                "--db-config", self.db_config, "--install-config", self.install_config, *extra]
        completed = self._run(args)
        code = getattr(completed, "returncode", 0)
        out = (getattr(completed, "stdout", "") or "").strip()
        if not out:
            # An empty stdout is an exec failure, not a malformed response: say which.
            detail = " ".join((getattr(completed, "stderr", "") or "").split())[:200]
            raise Rejected("CONTROL_NO_OUTPUT exit=" + str(code) + (" " + detail if detail else ""))
        require_single_line(out)
        try:
            body = json.loads(out)
        except ValueError as failure:
            raise Rejected("CONTROL_RESPONSE_UNREADABLE") from failure
        if body.get("result") != "OK":
            reason = body.get("reason") or "CONTROL_REFUSED"
            raise Rejected(str(reason))
        if code != 0:
            raise Rejected("CONTROL_EXIT_STATUS " + str(code))
        return body


def require_single_line(text):
    protocol.require(text and "\n" not in text, "CONTROL_RESPONSE_NOT_SINGLE_LINE")


# ------------------------------------------------------------------ install file


def read_properties(path, keys):
    path = Path(path)
    protocol.require(path.is_file(), "INSTALL_CONFIG_MISSING")
    values = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        stripped = line.strip()
        if not stripped or stripped.startswith("#") or "=" not in stripped:
            continue
        name, value = stripped.split("=", 1)
        name = name.strip()
        protocol.require(name not in values, "INSTALL_CONFIG_DUPLICATE_KEY")
        values[name] = value.strip()
    missing = [key for key in keys if key not in values]
    protocol.require(not missing, "INSTALL_CONFIG_INCOMPLETE " + ",".join(missing))
    return values


def installation_from(path):
    values = read_properties(path, IDENTITY_KEYS)
    installation = {
        "installation_id": values["installation.id"],
        "deployment_id": values["deployment.id"],
        "storage_id": values["storage.id"],
        "restore_epoch": values["restore.epoch"],
        "operation_id": values["install.operation"],
    }
    for key in IDENTITY_KEYS:
        protocol.require(values[key].isascii() and 0 < len(values[key]) <= 512, "INSTALL_ID_INVALID " + key)
    protocol.require(protocol.is_hex64(installation["restore_epoch"]), "INSTALL_RESTORE_EPOCH_INVALID")
    protocol.require(protocol.is_hex64(installation["operation_id"]), "INSTALL_OPERATION_INVALID")
    return installation


# ------------------------------------------------------------------------ tool


class HostTool:
    def __init__(self, root, docker=None, control_factory=Control, journal_root=None):
        self.ledger = ledger_module.Ledger(root)
        self.journal = observation_journal.ObservationJournal(journal_root or (Path(root) / "journal"))
        self.docker = docker or docker_host.Docker()
        self._control_factory = control_factory

    # -------------------------------------------------------------- key material

    def keygen(self, install_config, evidence_root):
        installation = installation_from(install_config)
        keys = Path(self.ledger.root) / "keys"
        private, public = protocol.generate_key(keys)
        key_id = protocol.key_id(public)
        ledger = ledger_module.Ledger.create(self.ledger.root, installation, key_id)
        ledger.journal("keygen", key_id=key_id, public_key=str(public))
        Path(evidence_root).mkdir(parents=True, exist_ok=True)
        if os.name == "posix":
            os.chmod(evidence_root, 0o755)
        emit({
            "result": "OK",
            "command": "keygen",
            "key_id": key_id,
            "private_key": str(private),
            "public_key": str(public),
            "ledger": str(ledger.path),
            "evidence_root": str(evidence_root),
            "next": "provision the public key file into the app's trust.public-key path (read-only)",
        })

    def install_trust(self, install_config, name="trust-public.pem"):
        """Copy the public half into the installation's configuration directory.

        The application reads `trust.public-key` from there. It must be owned like the directory
        (the installer's uid) and must not be group- or world-writable, or `readPublicKey`'s
        sibling checks refuse it, so the copy fixes ownership when the host runs as root.
        """
        _, public = self.key_paths()
        directory = Path(install_config).resolve().parent
        protocol.require(directory.is_dir(), "INSTALL_CONFIG_DIRECTORY_MISSING")
        target = directory / name
        target.write_bytes(public.read_bytes())
        if os.name == "posix":
            owner = directory.stat()
            try:
                os.chown(target, owner.st_uid, owner.st_gid)
            except OSError:
                pass
            os.chmod(target, 0o644)
        emit({"result": "OK", "command": "install-trust", "public_key": str(target),
              "key_id": protocol.key_id(public)})

    def key_paths(self):
        keys = Path(self.ledger.root) / "keys"
        private, public = keys / "signing.key.pem", keys / "trusted.pub.pem"
        protocol.require(private.is_file() and public.is_file(), "SIGNING_KEY_MISSING: run `keygen` first")
        return private, public

    def control(self, container):
        return self._control_factory(container)

    def evidence_root(self, requested):
        protocol.require(requested is not None, "--evidence is required")
        root = Path(requested)
        protocol.require(root.is_dir(), "EVIDENCE_DIRECTORY_MISSING")
        return root

    def _adopt(self, root, message_digest):
        """Make a published file readable by the application, not just by the operator.

        `ContainerProofCodec.readFile` requires the evidence file and its directory to have the
        same owner, and refuses group- or world-writable bits. The host writes as root while the
        container reads as its own uid, so a freshly published file has to inherit the directory's
        ownership or the gate refuses evidence that is otherwise perfectly valid.
        """
        if os.name != "posix":
            return
        path = Path(root) / (message_digest + ".json")
        try:
            owner = Path(root).stat()
            os.chown(path, owner.st_uid, owner.st_gid)
            os.chmod(path, 0o644)
        except OSError:
            # Not root: the operator owns the directory and the file already matches it.
            pass

    def publish(self, root, envelope):
        message_digest = protocol.publish_evidence(root, envelope)
        self._adopt(root, message_digest)
        return message_digest

    # ------------------------------------------------------------------ register

    def register(self, container, evidence, recovery=None, setup_code=False):
        private, public = self.key_paths()
        key_id = protocol.key_id(public)
        root = self.evidence_root(evidence)
        control = self.control(container)
        state = self.ledger.load()
        self.ledger.require_installation(state, state["installation"])
        installation = state["installation"]

        observation = self.docker.inspect(container)
        protocol.require(observation is not None, "CONTAINER_NOT_FOUND")
        protocol.require(observation.running, "CONTAINER_NOT_RUNNING")
        engine_id = self.docker.engine_id()

        self.ledger.journal("register.begin", container=container, container_id=observation.container_id,
                            recovery=bool(recovery))
        challenge = control.invoke("challenge")["data"]
        require_challenge(challenge, installation)

        existing = self.ledger.registration_for_start(state, observation.container_id, observation.started_at)
        same_incarnation = (existing is not None
                            and existing.get("app_incarnation") == challenge["appIncarnation"]
                            and existing["state"] == "COMMITTED")
        if same_incarnation and not recovery:
            emit({"result": "OK", "command": "register", "state": "ALREADY_COMMITTED",
                  "registration_digest": existing["digest"], "deployment_epoch": existing["deployment_epoch"],
                  "app_incarnation": existing["app_incarnation"]})
            return

        payload = {
            "version": 2,
            "key_id": key_id,
            "deployment_id": challenge["deploymentId"],
            "storage_id": challenge["storageId"],
            "type": "registration",
            "deployment_epoch": int(challenge["deploymentEpoch"]),
            "startup_challenge": challenge["startupChallenge"],
            "app_incarnation": challenge["appIncarnation"],
            "engine_id": engine_id,
            "container_id": observation.container_id,
            "started_at": observation.started_at,
            "host_ledger_id": state["ledger_id"],
            "restore_epoch": challenge["restoreEpoch"],
            "continuity_digest": docker_host.continuity_digest(engine_id, observation.container_id),
            "installation_id": challenge["installationId"],
            "maintenance_mode": "NONE",
        }
        if recovery:
            payload["maintenance_mode"] = "RECOVERY"
            payload["operation_id"] = recovery["operation_id"]
            payload["consumed_proof_digest"] = recovery["consumed_proof_digest"]
            payload["consumed_generation"] = int(recovery["consumed_generation"])

        proposal = protocol.sign(payload, private)
        proposal_digest = self.publish(root, proposal)
        record = dict(
            digest=proposal_digest,
            state="PROPOSED",
            deployment_epoch=payload["deployment_epoch"],
            startup_challenge=payload["startup_challenge"],
            app_incarnation=payload["app_incarnation"],
            engine_id=engine_id,
            container_id=observation.container_id,
            started_at=observation.started_at,
            continuity_digest=payload["continuity_digest"],
            host_ledger_id=state["ledger_id"],
            key_id=key_id,
            maintenance_mode=payload["maintenance_mode"],
            operation_id=payload.get("operation_id"),
            consumed_proof_digest=payload.get("consumed_proof_digest"),
            consumed_generation=payload.get("consumed_generation"),
            container=container,
            created_at=ledger_module.utc_now(),
            commit_digest=None,
        )
        recorded = self.ledger.mutate(lambda current: self.ledger.record_registration(current, record))
        # A registration this ledger already holds is a replay, not a second claim on the
        # environment: the gate is re-asked because it is the authority (it answers
        # ALREADY_ACCEPTED for an envelope it already holds) and the record is left untouched,
        # so a recovery whose gate commit survived but whose ledger finish did not still completes.
        replayed = recorded["state"] == "COMMITTED"
        if replayed:
            self.ledger.journal("register.replayed", digest=proposal_digest, state=recorded["state"])

        try:
            accepted = control.invoke("accept", "--evidence", proposal_digest)["data"]
        except protocol.Rejected as refusal:
            # A proposal the gate refused is not a claim on this container start. Marking it keeps
            # the ledger honest and keeps a later, different proposal (for example a recovery
            # registration after a maintenance cycle) from being blocked by dead history. A record
            # that is already COMMITTED is never rewritten: a refusal there is a divergence to
            # report, not a fact to record over the registration the gate holds.
            if not replayed:
                self.ledger.mutate(lambda current: self.ledger.touch_registration(
                    current, proposal_digest, state="REFUSED",
                    refused_at=ledger_module.utc_now(), refusal=refusal_text(refusal)))
            self.ledger.journal("register.refused", digest=proposal_digest, reason=refusal_text(refusal))
            raise
        self.ledger.journal("register.proposed", digest=proposal_digest, status=accepted.get("result"))

        commit_payload = dict(payload)
        commit_payload["type"] = "registration-commit"
        commit_payload["registration_digest"] = proposal_digest
        commit = protocol.sign(commit_payload, private)
        commit_digest = self.publish(root, commit)
        committed = control.invoke("accept", "--evidence", commit_digest)["data"]
        self.ledger.journal("register.committed", digest=proposal_digest, commit=commit_digest,
                            status=committed.get("result"))

        def finish(current):
            self.ledger.touch_registration(current, proposal_digest, state="COMMITTED",
                                           commit_digest=commit_digest, committed_at=ledger_module.utc_now())

        if not replayed:
            self.ledger.mutate(finish)

        if setup_code:
            self.issue_setup_code(container, announce=False)

        emit({"result": "OK", "command": "register", "state": committed.get("result"),
              "registration_digest": proposal_digest, "commit_digest": commit_digest,
              "deployment_epoch": payload["deployment_epoch"],
              "app_incarnation": payload["app_incarnation"],
              "registration_state": committed.get("registrationState"),
              "maintenance_mode": payload["maintenance_mode"]})

    # ---------------------------------------------------------------- maintenance

    def maint_begin(self, container, operation, old_registration=None):
        _, public = self.key_paths()
        control = self.control(container)
        state = self.ledger.load()
        installation = state["installation"]
        if old_registration is None:
            old_registration = self.ledger.latest_registration(state)["digest"]
        record = self.ledger.committed_registration(state, old_registration)

        # Verify the old environment BEFORE the gate freezes anything. The gate has no "abandon"
        # hold call, so a refusal after `maintenance-begin` leaves a frozen deployment that no later
        # command can finish -- discovered on a real host, where one refused freeze made every
        # following maintenance answer "another maintenance active".
        observed_container = self.docker.inspect(record["container"])
        protocol.require(observed_container is not None, "OLD_CONTAINER_NOT_FOUND")
        protocol.require(observed_container.container_id == record["container_id"], "OLD_CONTAINER_REPLACED")
        protocol.require(observed_container.running, "OLD_CONTAINER_NOT_RUNNING")
        # A same-id restart is the one recoverable death. The registered incarnation is gone and only
        # an exact fence can certify that, but the freeze itself is still sound: the frozen set comes
        # from the database, which the restarted incarnation reads as well. Recording the *registered*
        # start time here is what keeps `--mode stop` closed (STOP_TARGET_RESTARTED) and `--mode fence`
        # open, instead of making an unplanned crash unrecoverable.
        restarted = observed_container.started_at != record["started_at"]

        self.ledger.journal("maintenance.begin", operation=operation, old_registration=old_registration)
        snapshot = control.invoke("maintenance-begin", "--operation", operation,
                                  "--old-registration", old_registration)["data"]
        verified = verify_snapshot(snapshot, installation, public, old_registration)

        operation_record = {
            "operation_id": operation,
            "old_registration_digest": old_registration,
            "container": record["container"],
            "old_container_id": record["container_id"],
            "old_started_at": record["started_at"],
            "old_app_incarnation": record["app_incarnation"],
            "old_deployment_epoch": record["deployment_epoch"],
            "engine_id": record["engine_id"],
            "continuity_digest": record["continuity_digest"],
            "recovery_path": "fence" if restarted else "stop",
            "maintenance_revision": verified["revision"],
            "coverage": verified["coverage"],
            "intent_set_hash": verified["intent_set_hash"],
            "intents": verified["intents"],
            "state": "ACTIVE",
            "certificate_digest": None,
            "before_observation": None,
            "after_observation": None,
            "evidence_hash": None,
            "proof_digest": None,
            "generation": None,
            "created_at": ledger_module.utc_now(),
        }
        existing = self.ledger.operation(state, operation)
        if existing is None:
            self.ledger.mutate(lambda current: self.ledger.record_operation(current, operation_record))
        else:
            protocol.require(existing["old_registration_digest"] == old_registration, "MAINTENANCE_RETRY_CONFLICT")
            protocol.require(existing["intent_set_hash"] == verified["intent_set_hash"], "MAINTENANCE_SNAPSHOT_CHANGED")
            operation_record = existing

        emit({"result": "OK", "command": "maint-begin", "operation_id": operation,
              "old_registration_digest": old_registration, "maintenance_revision": verified["revision"],
              "coverage": verified["coverage"], "intent_set_hash": verified["intent_set_hash"],
              "frozen_intents": len(verified["intents"]),
              "phases": sorted({item["phase"] for item in verified["intents"]}),
              "recovery_path": operation_record.get("recovery_path", "stop"),
              "state": operation_record["state"]})

    def stop_and_certify(self, container, operation, evidence, grace=30, mode="stop", live_identity=None):
        private, public = self.key_paths()
        key_id = protocol.key_id(public)
        root = self.evidence_root(evidence)
        state = self.ledger.load()
        installation = state["installation"]
        record = self.ledger.operation(state, operation)
        protocol.require(record is not None, "UNKNOWN_OPERATION")
        protocol.require(record["state"] in ("ACTIVE", "CERTIFIED"), "OPERATION_STATE " + record["state"])

        if record["state"] == "CERTIFIED":
            emit({"result": "OK", "command": "stop-and-certify", "state": "ALREADY_CERTIFIED",
                  "certificate_digest": record["certificate_digest"]})
            return

        if mode == "fence":
            certify_fence(self, record, operation, root, key_id, state, installation, private, live_identity)
            return
        protocol.require(mode == "stop", "CERTIFICATE_MODE_INVALID " + str(mode))

        before_digest = record.get("before_observation")
        if before_digest:
            before = docker_host.Observation(**{_snake(k): v for k, v in
                                                self.journal.read(before_digest)["payload"].items()})
            before.running = bool(before.running)
        else:
            before = self.docker.inspect(record["container"])
            protocol.require(before is not None, "STOP_TARGET_UNKNOWN")
            protocol.require(before.container_id == record["old_container_id"], "STOP_TARGET_REPLACED")
            protocol.require(before.started_at == record["old_started_at"], "STOP_TARGET_RESTARTED")
            protocol.require(before.running, "STOP_TARGET_WAS_NOT_RUNNING_BEFORE")
            before_digest = self.journal.record("stop-before", before.as_dict())
            self.ledger.mutate(lambda current: self.ledger.touch_operation(
                current, operation, before_observation=before_digest))

        self.ledger.journal("maintenance.stop", operation=operation, container=record["container"])
        if before.running:
            self.docker.stop(record["container"], grace=grace)

        after = self._await_stopped(record["container"], attempts=20)
        docker_host.require_exact_stop(before, after)
        after_digest = self.journal.record("stop-after", after.as_dict())
        evidence_hash = self.journal.record("stop-evidence", {
            "before": before_digest,
            "after": after_digest,
            "engineId": record["engine_id"],
            "observedAt": docker_host.utc_now(),
        })

        certificate = {
            "version": 2,
            "key_id": key_id,
            "deployment_id": installation["deployment_id"],
            "storage_id": installation["storage_id"],
            "host_ledger_id": state["ledger_id"],
            "restore_epoch": installation["restore_epoch"],
            "engine_id": record["engine_id"],
            "type": "stop-certificate",
            "action": "certify-exact-environment-stopped",
            "certificate_id": certificate_id(operation, record, evidence_hash),
            "evidence_kind": "exact-incarnation-stop",
            "validation_policy": "linux-jvm-pg-v1",
            "old_container_id": record["old_container_id"],
            "old_started_at": record["old_started_at"],
            "old_deployment_epoch": record["old_deployment_epoch"],
            "old_registration_digest": record["old_registration_digest"],
            "old_intents": record["intents"],
            "old_intent_set_hash": record["intent_set_hash"],
            "evidence_hash": evidence_hash,
            "old_app_incarnation": record["old_app_incarnation"],
            "installation_id": installation["installation_id"],
            "operation_id": operation,
            "maintenance_revision": record["maintenance_revision"],
            "coverage": record["coverage"],
        }
        certificate_digest = self.publish(root, protocol.sign(certificate, private))
        self.ledger.mutate(lambda current: self.ledger.touch_operation(
            current, operation, state="CERTIFIED", certificate_digest=certificate_digest,
            after_observation=after_digest, evidence_hash=evidence_hash))
        self.ledger.journal("maintenance.certified", operation=operation, certificate=certificate_digest,
                            stopped_at=after.status)
        emit({"result": "OK", "command": "stop-and-certify", "state": "CERTIFIED",
              "certificate_digest": certificate_digest, "coverage": record["coverage"],
              "evidence_hash": evidence_hash, "container_status": after.status})

    def _await_stopped(self, container, attempts):
        last = None
        for _ in range(attempts):
            last = self.docker.inspect(container)
            if last is not None and not last.running:
                return last
            time.sleep(0.5)
        return last

    # -------------------------------------------------------------------- recover

    def recover(self, container, operation, evidence):
        private, public = self.key_paths()
        root = self.evidence_root(evidence)
        state = self.ledger.load()
        installation = state["installation"]
        record = self.ledger.operation(state, operation)
        protocol.require(record is not None, "UNKNOWN_OPERATION")
        protocol.require(record["state"] in ("CERTIFIED", "PROOF_CONSUMED"), "OPERATION_STATE " + record["state"])

        self.ledger.journal("recovery.begin", operation=operation)
        challenge = self.control(container).invoke("challenge")["data"]
        require_challenge(challenge, installation)

        if record["state"] == "PROOF_CONSUMED":
            emit({"result": "OK", "command": "recover", "state": "ALREADY_CONSUMED",
                  "proof_digest": record["proof_digest"], "generation": record["generation"]})
            return

        generation = int(challenge["generation"]) + 1
        proof = {
            "version": 2,
            "key_id": protocol.key_id(public),
            "deployment_id": installation["deployment_id"],
            "storage_id": installation["storage_id"],
            "type": "recovery-proof",
            "action": "interrupt-exact-intents",
            "proof_id": proof_id(operation, record["certificate_digest"], generation, challenge["appIncarnation"]),
            "engine_id": record["engine_id"],
            "old_container_id": record["old_container_id"],
            "old_started_at": record["old_started_at"],
            "old_deployment_epoch": record["old_deployment_epoch"],
            "old_registration_digest": record["old_registration_digest"],
            "old_intents": record["intents"],
            "old_intent_set_hash": record["intent_set_hash"],
            "target_startup_challenge": challenge["startupChallenge"],
            "target_deployment_epoch": int(challenge["deploymentEpoch"]),
            "generation": generation,
            "evidence_hash": record["evidence_hash"],
            "host_ledger_id": state["ledger_id"],
            "restore_epoch": installation["restore_epoch"],
            "operation_id": operation,
            "certificate_digest": record["certificate_digest"],
            "target_app_incarnation": challenge["appIncarnation"],
            "proof_revision": int(record.get("proof_revision") or 1),
            "installation_id": installation["installation_id"],
            "maintenance_revision": record["maintenance_revision"],
            "coverage": record["coverage"],
            "old_app_incarnation": record["old_app_incarnation"],
            "target_revision": int(challenge["revision"]),
        }
        proof_digest = self.publish(root, protocol.sign(proof, private))
        accepted = self.control(container).invoke("accept", "--evidence", proof_digest)["data"]
        self.ledger.mutate(lambda current: self.ledger.touch_operation(
            current, operation, state="PROOF_CONSUMED", proof_digest=proof_digest, generation=generation,
            proof_revision=proof["proof_revision"]))
        self.ledger.journal("recovery.consumed", operation=operation, proof=proof_digest,
                            generation=generation, status=accepted.get("result"))
        emit({"result": "OK", "command": "recover", "state": accepted.get("result"),
              "proof_digest": proof_digest, "generation": generation,
              "coverage": record["coverage"], "intents": len(record["intents"]),
              "next": "register --container <name> --evidence <evidence> --operation <id> "
                      "--proof " + str(proof_digest) + " --generation " + str(generation)
                      + "; the queue stays paused until an operator resumes it"})

    # --------------------------------------------------------------------- status

    def status(self, container):
        # Read-only diagnostic: an operator debugging a fresh installation has no ledger yet, and
        # refusing to describe the gate for that reason would hide the thing they need to see.
        state = self.ledger.load() if self.ledger.path.is_file() else None
        body = self.control(container).invoke("status")["data"]
        challenge = body.get("binding") or {}
        emit({
            "result": "OK",
            "command": "status",
            "identity_source": body.get("identitySource"),
            "trust_state": challenge.get("trustState"),
            "registration_state": body.get("registrationState"),
            "registration_digest": body.get("registrationDigest"),
            "maintenance_operation": body.get("maintenanceOperation"),
            "maintenance_state": body.get("maintenanceState"),
            "deployment_epoch": challenge.get("deploymentEpoch"),
            "app_incarnation": challenge.get("appIncarnation"),
            "generation": challenge.get("generation"),
            "revision": challenge.get("revision"),
            "receipts": len(body.get("receipts") or []),
            "host_ledger": ledger_summary(state) if state else None,
        })

    def verify_ledger(self, evidence=None):
        _, public = self.key_paths()
        state = self.ledger.load()
        checked = 0
        if evidence:
            root = Path(evidence)
            for path in sorted(root.glob("*.json")):
                protocol.read_evidence(root, path.stem, public)
                checked += 1
        for record in state["registrations"]:
            protocol.require(protocol.is_hex64(record["digest"]), "LEDGER_DIGEST_INVALID")
            checked += 1
        emit({"result": "OK", "command": "verify-ledger", "key_id": state["key_id"], "checked": checked,
              "registrations": len(state["registrations"]), "operations": len(state["operations"])})

    # --------------------------------------------------------------- setup code

    def issue_setup_code(self, container, announce=True):
        state = self.ledger.load()
        try:
            self.ledger.mutate(lambda current: self.ledger.note_setup_code(current, container))
        except Rejected as refusal:
            if str(refusal) != "SETUP_CODE_ALREADY_ISSUED":
                raise
            emit({"result": "OK", "command": "issue-setup-code", "state": "ALREADY_ISSUED",
                  "note": "a setup code was already issued for this container; it is never reissued "
                          "or stored by the host tool"})
            return
        self.ledger.journal("setup-code.issued", container=container)
        if announce:
            emit({"result": "OK", "command": "issue-setup-code", "state": "ATTACH",
                  "note": "run this in an interactive terminal; the code is printed once and never "
                          "stored: docker exec -it " + container + " java -jar " + APP_JAR
                          + " --issue-setup-code --key-file /etc/agentsmaster/auth.key "
                            "--db-config " + DEFAULT_DB_CONFIG})


# ------------------------------------------------------------------- helpers


def certify_fence(tool, record, operation, root, key_id, state, installation, private, live_identity):
    """Controlled same-id fence: the container id survived, its incarnation did not.

    This is the only signable evidence when the application's PID 1 died and the container came back
    under the same id. Daemon continuity is unchanged (same engine, same container), the start
    timestamp moved, and the previous incarnation is provably gone: either the container is stopped
    now (`stopped-current`, so there is no current incarnation to name) or it runs with a different
    incarnation read from the live identity on the volume the host owns (`running-current`).
    """
    current = tool.docker.inspect(record["container"])
    protocol.require(current is not None, "STOP_TARGET_UNKNOWN")
    protocol.require(current.container_id == record["old_container_id"], "STOP_TARGET_REPLACED")
    protocol.require(current.started_at != record["old_started_at"],
                     "FENCE_HAS_NO_RESTART the container start time never moved; nothing was fenced")
    protocol.require(docker_host.continuity_digest(record["engine_id"], current.container_id)
                     == record["continuity_digest"], "FENCE_CONTINUITY_CHANGED")

    if current.running:
        protocol.require(live_identity is not None, "LIVE_IDENTITY_PATH_REQUIRED")
        incarnation = read_live_incarnation(live_identity)
        protocol.require(incarnation != record["old_app_incarnation"], "FENCE_INCARNATION_NOT_CHANGED")
        evidence_mode, fenced_incarnation = "running-current", incarnation
    else:
        evidence_mode, fenced_incarnation = "stopped-current", None

    evidence_hash = tool.journal.record("fence-evidence", {
        "observed": current.as_dict(),
        "registeredStartedAt": record["old_started_at"],
        "registeredIncarnation": record["old_app_incarnation"],
        "evidenceMode": evidence_mode,
        "fencedAppIncarnation": fenced_incarnation,
        "continuityDigest": record["continuity_digest"],
        "observedAt": docker_host.utc_now(),
    })
    certificate = {
        "version": 2,
        "key_id": key_id,
        "deployment_id": installation["deployment_id"],
        "storage_id": installation["storage_id"],
        "host_ledger_id": state["ledger_id"],
        "restore_epoch": installation["restore_epoch"],
        "engine_id": record["engine_id"],
        "type": "fence-certificate",
        "action": "certify-controlled-same-id-fence",
        # Deterministic, so an exact retry reproduces the same certificate id instead of a new one.
        "certificate_id": protocol.sha256(protocol.canonical({
            "action": "certify-controlled-same-id-fence",
            "evidence_hash": evidence_hash,
            "fenced_started_at": current.started_at,
            "old_container_id": record["old_container_id"],
            "operation_id": operation,
        })),
        "evidence_kind": "controlled-same-id-fence",
        "validation_policy": "continuous-daemon-runc-pg-v1",
        "old_container_id": record["old_container_id"],
        "old_started_at": record["old_started_at"],
        "old_deployment_epoch": record["old_deployment_epoch"],
        "old_registration_digest": record["old_registration_digest"],
        "old_intents": record["intents"],
        "old_intent_set_hash": record["intent_set_hash"],
        "evidence_hash": evidence_hash,
        "old_app_incarnation": record["old_app_incarnation"],
        "fenced_started_at": current.started_at,
        "fenced_app_incarnation": fenced_incarnation,
        "continuity_digest": record["continuity_digest"],
        "evidence_mode": evidence_mode,
        "installation_id": installation["installation_id"],
        "operation_id": operation,
        "maintenance_revision": record["maintenance_revision"],
        "coverage": record["coverage"],
    }
    certificate_digest = tool.publish(root, protocol.sign(certificate, private))
    tool.ledger.mutate(lambda current_ledger: tool.ledger.touch_operation(
        current_ledger, operation, state="CERTIFIED", certificate_digest=certificate_digest,
        evidence_hash=evidence_hash, evidence_mode=evidence_mode))
    tool.ledger.journal("maintenance.fenced", operation=operation, certificate=certificate_digest,
                        mode=evidence_mode)
    emit({"result": "OK", "command": "stop-and-certify", "state": "CERTIFIED",
          "certificate_digest": certificate_digest, "coverage": record["coverage"],
          "evidence_mode": evidence_mode, "fenced_started_at": current.started_at,
          "fenced_app_incarnation": fenced_incarnation})


def read_live_incarnation(path):
    """The incarnation the current PID 1 wrote. The host owns this volume; the app only reads it."""
    body = protocol.load_json(Path(path).read_bytes())
    incarnation = body.get("incarnation")
    protocol.require(isinstance(incarnation, str) and len(incarnation) == 36, "LIVE_IDENTITY_INVALID")
    return incarnation



def refusal_text(failure):
    """One bounded printable line. The reason is the operator's only clue, so it is never swallowed."""
    message = " ".join(str(failure).split()) or type(failure).__name__
    return message[:300]


def emit(body):
    sys.stdout.write(protocol.canonical(body).decode("ascii") + "\n")
    sys.stdout.flush()


def require_challenge(challenge, installation):
    for payload_key, identity_key in (("installationId", "installation_id"), ("deploymentId", "deployment_id"),
                                      ("storageId", "storage_id"), ("restoreEpoch", "restore_epoch")):
        protocol.require(challenge.get(payload_key) == installation[identity_key], "CHALLENGE_INSTALLATION_MISMATCH")
    protocol.require(protocol.is_hex64(challenge.get("startupChallenge")), "CHALLENGE_INVALID")
    protocol.require(isinstance(challenge.get("appIncarnation"), str), "CHALLENGE_INVALID")
    protocol.require(int(challenge.get("deploymentEpoch", 0)) >= 1, "CHALLENGE_INVALID")


def verify_snapshot(snapshot, installation, public, old_registration_digest):
    """Re-derive everything the app claims about the frozen set before the host signs anything."""
    for key in ("operationId", "oldRegistrationDigest", "revision", "state", "coverage", "intentSetHash", "intents"):
        protocol.require(key in snapshot, "MAINTENANCE_SNAPSHOT_INCOMPLETE " + key)
    protocol.require(snapshot["oldRegistrationDigest"] == old_registration_digest, "MAINTENANCE_SNAPSHOT_OTHER_ENVIRONMENT")
    protocol.require(int(snapshot["revision"]) >= 1, "MAINTENANCE_REVISION_INVALID")
    protocol.require(snapshot["coverage"] in ("EMPTY", "NONEMPTY"), "MAINTENANCE_COVERAGE_INVALID")

    envelope = snapshot["oldRegistration"]
    payload = protocol.verify(envelope, public)
    protocol.require(payload["type"] == "registration", "OLD_REGISTRATION_NOT_A_REGISTRATION")
    protocol.require(protocol.digest(payload) == old_registration_digest, "OLD_REGISTRATION_DIGEST_MISMATCH")
    for key in ("installation_id", "deployment_id", "storage_id", "restore_epoch"):
        protocol.require(payload[key] == installation[key], "OLD_REGISTRATION_INSTALLATION_MISMATCH")

    intents = [frozen_intent(item) for item in snapshot["intents"]]
    protocol.require(len(intents) <= protocol.MAX_INTENTS, "FROZEN_SET_TOO_LARGE")
    protocol.require(protocol.intent_hash(intents) == snapshot["intentSetHash"], "FROZEN_SET_HASH_MISMATCH")
    protocol.require((not intents) == (snapshot["coverage"] == "EMPTY"), "FROZEN_SET_COVERAGE_MISMATCH")
    return {"operation_id": snapshot["operationId"], "revision": int(snapshot["revision"]),
            "state": snapshot["state"], "coverage": snapshot["coverage"],
            "intent_set_hash": snapshot["intentSetHash"], "intents": intents}


def frozen_intent(item):
    """The app renders records as camelCase; the signed set is the snake_case array it hashed."""
    intent_id = item.get("intentId", item.get("intent_id"))
    run_id = item.get("executionId", item.get("run_id"))
    phase = item.get("phase")
    command_hash = item.get("commandHash", item.get("command_hash"))
    protocol.require(protocol.is_hex64(intent_id), "FROZEN_INTENT_INVALID")
    protocol.require(isinstance(run_id, str) and run_id, "FROZEN_INTENT_INVALID")
    protocol.require(phase in protocol.OPEN_PHASES, "FROZEN_PHASE_INVALID")
    if phase == "RESERVED":
        protocol.require(command_hash is None, "FROZEN_RESERVED_HASH_MUST_BE_NULL")
    else:
        protocol.require(protocol.is_hex64(command_hash), "FROZEN_HASH_REQUIRED")
    return {"intent_id": intent_id, "run_id": run_id, "phase": phase, "command_hash": command_hash}


def certificate_id(operation, record, evidence_hash):
    return protocol.sha256(protocol.canonical({
        "action": "certify-exact-environment-stopped",
        "evidence_hash": evidence_hash,
        "old_container_id": record["old_container_id"],
        "old_started_at": record["old_started_at"],
        "operation_id": operation,
    }))


def proof_id(operation, certificate_digest, generation, target_incarnation):
    return protocol.sha256(protocol.canonical({
        "action": "interrupt-exact-intents",
        "certificate_digest": certificate_digest,
        "generation": generation,
        "operation_id": operation,
        "target_app_incarnation": target_incarnation,
    }))


def ledger_summary(state):
    return {"ledger_id": state["ledger_id"], "key_id": state["key_id"],
            "registrations": len(state["registrations"]), "operations": len(state["operations"])}


def _snake(name):
    return {"containerId": "container_id", "startedAt": "started_at", "running": "running", "status": "status",
            "restartCount": "restart_count", "image": "image", "name": "name", "pid": "pid"}[name]


# ------------------------------------------------------------------------- CLI


def build_parser():
    parser = argparse.ArgumentParser(prog="host_maintenance.py", description=__doc__)
    parser.add_argument("--root", required=True, help="host ledger directory (private, 0700)")
    sub = parser.add_subparsers(dest="command", required=True)

    keygen = sub.add_parser("keygen", help="create the signing key and the host ledger")
    keygen.add_argument("--install-config", required=True)
    keygen.add_argument("--evidence", required=True)

    trust = sub.add_parser("install-trust", help="place the public key in the installation config")
    trust.add_argument("--install-config", required=True)

    register = sub.add_parser("register", help="two-phase registration of the running container")
    register.add_argument("--container", required=True)
    register.add_argument("--evidence", required=True)
    register.add_argument("--operation")
    register.add_argument("--proof")
    register.add_argument("--generation", type=int)
    register.add_argument("--issue-setup-code", action="store_true")

    begin = sub.add_parser("maint-begin", help="freeze the exact unresolved set of the old environment")
    begin.add_argument("--container", required=True)
    begin.add_argument("--operation", required=True)
    begin.add_argument("--old-registration")

    certify = sub.add_parser("stop-and-certify", help="sign the death certificate of the old environment")
    certify.add_argument("--container", required=True)
    certify.add_argument("--operation", required=True)
    certify.add_argument("--evidence", required=True)
    certify.add_argument("--grace", type=int, default=30)
    # `stop` observes the exact stop we cause ourselves; `fence` is the only signable evidence when
    # PID 1 died and the container came back under the same id.
    certify.add_argument("--mode", choices=("stop", "fence"), default="stop")
    certify.add_argument("--live-identity", help="host path to data/live/live.json, for --mode fence")

    recover = sub.add_parser("recover", help="sign and consume the recovery proof")
    recover.add_argument("--container", required=True)
    recover.add_argument("--operation", required=True)
    recover.add_argument("--evidence", required=True)

    status = sub.add_parser("status", help="read the gate snapshot without changing anything")
    status.add_argument("--container", required=True)

    verify = sub.add_parser("verify-ledger", help="re-verify every stored envelope offline")
    verify.add_argument("--evidence")

    setup = sub.add_parser("issue-setup-code", help="attach a TTY once to issue a setup code")
    setup.add_argument("--container", required=True)
    return parser


def main(argv):
    arguments = build_parser().parse_args(argv)
    tool = HostTool(arguments.root)
    try:
        if arguments.command == "keygen":
            tool.keygen(arguments.install_config, arguments.evidence)
        elif arguments.command == "install-trust":
            tool.install_trust(arguments.install_config)
        elif arguments.command == "register":
            recovery = None
            if arguments.operation:
                protocol.require(protocol.is_hex64(arguments.operation), "OPERATION_ID_INVALID")
                protocol.require(protocol.is_hex64(arguments.proof), "PROOF_DIGEST_INVALID")
                protocol.require(arguments.generation and arguments.generation >= 1, "GENERATION_INVALID")
                recovery = {"operation_id": arguments.operation, "consumed_proof_digest": arguments.proof,
                            "consumed_generation": arguments.generation}
            tool.register(arguments.container, arguments.evidence, recovery, arguments.issue_setup_code)
        elif arguments.command == "maint-begin":
            tool.maint_begin(arguments.container, arguments.operation, arguments.old_registration)
        elif arguments.command == "stop-and-certify":
            tool.stop_and_certify(arguments.container, arguments.operation, arguments.evidence,
                                  arguments.grace, arguments.mode, arguments.live_identity)
        elif arguments.command == "recover":
            tool.recover(arguments.container, arguments.operation, arguments.evidence)
        elif arguments.command == "status":
            tool.status(arguments.container)
        elif arguments.command == "verify-ledger":
            tool.verify_ledger(arguments.evidence)
        elif arguments.command == "issue-setup-code":
            tool.issue_setup_code(arguments.container, announce=True)
        else:  # pragma: no cover - argparse rejects unknown commands first
            raise Rejected("UNKNOWN_COMMAND")
    except (ValueError, protocol.Rejected, OSError) as failure:
        emit({"result": "REFUSED", "reason": refusal_text(failure)})
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
