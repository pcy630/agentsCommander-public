"""Verify an exact stopped application and its signed maintenance evidence.

The caller holds the host ledger's exclusive lock across the entire backup and calls this
function before and after copying data. This module never acquires that lock or mutates the
ledger. Docker and filesystem changes made outside the host tool are not prevented by it.
"""

from dataclasses import dataclass, fields
from pathlib import Path
import sys

import opsutil

HOST = Path(__file__).resolve().parent / "host"
if str(HOST) not in sys.path:
    sys.path.insert(0, str(HOST))
import docker_host
import ledger
import observation_journal
import protocol


@dataclass(frozen=True)
class StoppedEvidence:
    installation_id: str
    deployment_id: str
    storage_id: str
    restore_epoch: str
    install_operation: str
    operation_id: str
    old_registration_digest: str
    container_id: str
    started_at: str
    restart_count: int
    engine_id: str
    host_ledger_id: str
    key_id: str
    certificate_digest: str
    maintenance_revision: int
    old_deployment_epoch: int
    old_app_incarnation: str
    coverage: str
    intent_set_hash: str
    evidence_hash: str


def _evidence(root, digest, public):
    protocol.require(protocol.is_hex64(digest), "BACKUP_EVIDENCE_DIGEST_INVALID")
    path = root / (digest + ".json")
    protocol.require(path.is_file() and not path.is_symlink(), "BACKUP_EVIDENCE_MISSING")
    envelope = protocol.read_evidence(root, digest, public)
    protocol.require(path.read_bytes() == protocol.canonical(envelope), "BACKUP_EVIDENCE_NOT_CANONICAL")
    return envelope["payload"]


def _observation(journal, digest, expected_kind):
    protocol.require(protocol.is_hex64(digest), "BACKUP_OBSERVATION_DIGEST_INVALID")
    path = journal.records / (digest + ".json")
    protocol.require(path.is_file() and not path.is_symlink(), "BACKUP_OBSERVATION_MISSING")
    body = journal.read(digest)
    protocol.require(body.get("kind") == expected_kind, "BACKUP_OBSERVATION_KIND_MISMATCH")
    return body["payload"]


def verify_stopped(install_dir, host_root, operation, *, previous=None, docker=None):
    """Return immutable evidence for an exact stop, or raise ``opsutil.Rejected``.

    ``previous`` binds a second inspection to the first; an externally induced start/stop or
    replacement is rejected. This does not establish that unrelated writers cannot modify a
    mounted directory or the database during the backup.
    """
    try:
        return _verify_stopped(install_dir, host_root, operation, previous=previous, docker=docker)
    except protocol.Rejected as failure:
        raise opsutil.Rejected(str(failure)) from failure
    except (OSError, ValueError, TypeError, KeyError, UnicodeError) as failure:
        raise opsutil.Rejected("BACKUP_STOP_EVIDENCE_INVALID") from failure


def verify_archived(install_dir, host_root, operation, expected):
    """Verify extracted signed evidence against manifest fields without accessing Docker.

    The archived public key is not an external trust root: this proves internal consistency,
    not who supplied the archive. The caller must securely extract into a private directory.
    """
    try:
        if isinstance(expected, dict):
            definitions = {item.name: item.type for item in fields(StoppedEvidence)}
            protocol.require(set(expected) == set(definitions), "BACKUP_MANIFEST_EVIDENCE_INVALID")
            protocol.require(all(type(expected[key]) is typ for key, typ in definitions.items()),
                             "BACKUP_MANIFEST_EVIDENCE_INVALID")
            expected = StoppedEvidence(**expected)
        protocol.require(isinstance(expected, StoppedEvidence), "BACKUP_MANIFEST_EVIDENCE_INVALID")
        snapshot, _ = _verify_material(install_dir, host_root, operation)
        protocol.require(snapshot == expected, "BACKUP_ARCHIVED_EVIDENCE_MISMATCH")
        return snapshot
    except protocol.Rejected as failure:
        raise opsutil.Rejected(str(failure)) from failure
    except (OSError, ValueError, TypeError, KeyError, UnicodeError) as failure:
        raise opsutil.Rejected("BACKUP_ARCHIVED_EVIDENCE_INVALID") from failure


def _verify_material(install_dir, host_root, operation):
    install, host_root = Path(install_dir), Path(host_root)
    config = install / "config"
    evidence_root = config / "evidence"
    protocol.require(protocol.is_hex64(operation), "BACKUP_OPERATION_INVALID")
    for path in (install, config, host_root, evidence_root, host_root / "keys",
                 host_root / "journal", host_root / "journal" / "observations"):
        protocol.require(path.is_dir() and not path.is_symlink(), "BACKUP_EVIDENCE_DIRECTORY_INVALID")
    for name in ("install.properties", "install.marker", "trust-public.pem"):
        path = config / name
        protocol.require(path.is_file() and not path.is_symlink(), "BACKUP_CONFIG_INVALID")
    properties = opsutil.read_properties(config / "install.properties")
    marker = opsutil.read_properties(config / "install.marker")
    fields = {"installation_id": "installation.id", "deployment_id": "deployment.id",
              "storage_id": "storage.id", "restore_epoch": "restore.epoch",
              "install_operation": "install.operation"}
    identity = {name: properties[key] for name, key in fields.items()}
    protocol.require(all(marker.get(key) == properties[key] for key in fields.values()),
                     "BACKUP_INSTALL_MARKER_MISMATCH")
    protocol.require(all(isinstance(v, str) and v.isascii() and 0 < len(v) <= 512
                         for v in identity.values()), "BACKUP_INSTALL_IDENTITY_INVALID")
    protocol.require(protocol.is_hex64(identity["restore_epoch"]) and
                     protocol.is_hex64(identity["install_operation"]), "BACKUP_INSTALL_IDENTITY_INVALID")

    host_ledger = ledger.Ledger(host_root)
    state = host_ledger.load()
    for key in protocol.INSTALLATION_KEYS:
        protocol.require(state["installation"].get(key) == identity[key], "BACKUP_LEDGER_INSTALLATION_MISMATCH")
    public = config / "trust-public.pem"
    host_public = host_root / "keys" / "trusted.pub.pem"
    host_private = host_root / "keys" / "signing.key.pem"
    protocol.require(host_public.is_file() and not host_public.is_symlink(), "BACKUP_HOST_PUBLIC_KEY_MISSING")
    protocol.require(host_private.is_file() and not host_private.is_symlink(), "BACKUP_HOST_PRIVATE_KEY_MISSING")
    opsutil.require_private(host_private, "host signing key")
    key_id = protocol.key_id(public)
    protocol.require(key_id == protocol.key_id(host_public) == state.get("key_id"), "BACKUP_TRUST_KEY_MISMATCH")
    private_public = protocol.openssl("pkey", "-in", host_private, "-pubout", "-outform", "DER")
    protocol.require(protocol.sha256(private_public) == key_id, "BACKUP_HOST_KEYPAIR_MISMATCH")
    record = host_ledger.operation(state, operation)
    protocol.require(record is not None and record.get("state") == "CERTIFIED", "BACKUP_STOP_NOT_CERTIFIED")
    registration_digest = record["old_registration_digest"]
    registration = host_ledger.committed_registration(state, registration_digest)
    proposal = _evidence(evidence_root, registration_digest, public)
    commit = _evidence(evidence_root, registration["commit_digest"], public)
    protocol.require(proposal.get("type") == "registration" and commit.get("type") == "registration-commit",
                     "BACKUP_REGISTRATION_INVALID")
    expected_commit = dict(proposal, type="registration-commit", registration_digest=registration_digest)
    protocol.require(commit == expected_commit, "BACKUP_REGISTRATION_COMMIT_MISMATCH")
    for key in (*protocol.INSTALLATION_KEYS, "engine_id", "container_id", "started_at", "app_incarnation",
                "deployment_epoch", "host_ledger_id", "key_id", "continuity_digest"):
        expected = identity[key] if key in identity else (state["ledger_id"] if key == "host_ledger_id"
                   else key_id if key == "key_id" else registration.get(key))
        protocol.require(proposal.get(key) == expected, "BACKUP_REGISTRATION_MISMATCH")
    for left, right in (("old_container_id", "container_id"), ("old_started_at", "started_at"),
                        ("old_app_incarnation", "app_incarnation"), ("old_deployment_epoch", "deployment_epoch"),
                        ("engine_id", "engine_id"), ("continuity_digest", "continuity_digest")):
        protocol.require(record.get(left) == registration.get(right), "BACKUP_LEDGER_OPERATION_MISMATCH")

    certificate_digest = record["certificate_digest"]
    cert = _evidence(evidence_root, certificate_digest, public)
    protocol.require(cert.get("type") == "stop-certificate" and
                     cert.get("action") == "certify-exact-environment-stopped", "BACKUP_EXACT_STOP_REQUIRED")
    expected = {**{key: identity[key] for key in protocol.INSTALLATION_KEYS},
                "key_id": key_id, "host_ledger_id": state["ledger_id"], "operation_id": operation,
                "old_registration_digest": registration_digest}
    for key in ("engine_id", "old_container_id", "old_started_at", "old_app_incarnation",
                "old_deployment_epoch", "maintenance_revision", "coverage", "evidence_hash"):
        expected[key] = record[key]
    expected["old_intent_set_hash"] = record["intent_set_hash"]
    expected["old_intents"] = record["intents"]
    protocol.require(all(cert.get(key) == value for key, value in expected.items()),
                     "BACKUP_CERTIFICATE_MISMATCH")

    journal = observation_journal.ObservationJournal(host_root / "journal")
    evidence = _observation(journal, record["evidence_hash"], "stop-evidence")
    protocol.require(evidence.get("before") == record["before_observation"] and
                     evidence.get("after") == record["after_observation"] and
                     evidence.get("engineId") == record["engine_id"], "BACKUP_STOP_EVIDENCE_MISMATCH")
    before = _observation(journal, record["before_observation"], "stop-before")
    after = _observation(journal, record["after_observation"], "stop-after")
    for observation in (before, after):
        protocol.require(observation.get("containerId") == record["old_container_id"] and
                         observation.get("startedAt") == record["old_started_at"], "BACKUP_STOP_OBSERVATION_MISMATCH")
    protocol.require(before.get("running") == 1 and after.get("running") == 0 and
                     after.get("status") in docker_host.STOPPED_STATUS, "BACKUP_STOP_OBSERVATION_INVALID")
    protocol.require(type(after.get("restartCount")) is int and after["restartCount"] >= 0 and
                     after.get("pid") == 0, "BACKUP_STOP_OBSERVATION_INVALID")
    snapshot = StoppedEvidence(**identity, operation_id=operation,
        old_registration_digest=registration_digest, container_id=record["old_container_id"],
        started_at=record["old_started_at"], restart_count=after["restartCount"],
        engine_id=record["engine_id"], host_ledger_id=state["ledger_id"], key_id=key_id,
        certificate_digest=certificate_digest, maintenance_revision=record["maintenance_revision"],
        old_deployment_epoch=record["old_deployment_epoch"], old_app_incarnation=record["old_app_incarnation"],
        coverage=record["coverage"], intent_set_hash=record["intent_set_hash"], evidence_hash=record["evidence_hash"])
    return snapshot, record["container"]


def _verify_stopped(install_dir, host_root, operation, *, previous, docker):
    snapshot, container_name = _verify_material(install_dir, host_root, operation)
    daemon = docker or docker_host.Docker()
    protocol.require(daemon.engine_id() == snapshot.engine_id, "BACKUP_DOCKER_ENGINE_MISMATCH")
    by_id = daemon.inspect(snapshot.container_id)
    by_name = daemon.inspect(container_name)
    for observed in (by_id, by_name):
        protocol.require(observed is not None and observed.container_id == snapshot.container_id and
                         observed.started_at == snapshot.started_at and not observed.running and
                         observed.status in docker_host.STOPPED_STATUS and observed.pid == 0 and
                         observed.restart_count == snapshot.restart_count, "BACKUP_APP_NOT_EXACTLY_STOPPED")
    protocol.require(previous is None or snapshot == previous, "BACKUP_STOP_EVIDENCE_CHANGED")
    return snapshot
