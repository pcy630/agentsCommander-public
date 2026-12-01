"""The host ledger: the operator side of the two-phase registration and maintenance history.

The ledger is *not* product state. `JdbcContainerExecutionGate` in PostgreSQL is the only
authority on whether an incarnation may execute; this file records what the host itself
observed and signed, so a crashed or repeated host command can resume instead of guessing.

Two files live in the ledger directory, both 0600 inside a 0700 directory:

* ``ledger.json`` — the authoritative record, replaced atomically;
* ``journal.jsonl`` — append-only events, fsynced per line, for crash forensics.

Every mutation takes one exclusive lock, so two host commands can never interleave a
registration or advance a deployment generation twice.
"""

from __future__ import annotations

import contextlib
import datetime as _datetime
import json
import os
import secrets
from pathlib import Path

import protocol

LEDGER_VERSION = 2
STALE_AFTER = 900

# The record fields the proposal digest binds. Two records carrying one digest must agree on all
# of them; a disagreement means they are different claims that happen to share a key.
CLAIM_FIELDS = ("deployment_epoch", "startup_challenge", "app_incarnation", "engine_id",
                "container_id", "started_at", "continuity_digest", "host_ledger_id", "key_id",
                "maintenance_mode", "operation_id", "consumed_proof_digest", "consumed_generation")


# One refusal type across the tool: callers catch `protocol.Rejected`.
Rejected = protocol.Rejected


def utc_now():
    return _datetime.datetime.now(_datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%S.%fZ")


class Ledger:
    def __init__(self, root):
        self.root = Path(root)
        self.path = self.root / "ledger.json"
        self.journal_path = self.root / "journal.jsonl"
        self.lock_path = self.root / "ledger.lock"

    # ------------------------------------------------------------ lifecycle

    @classmethod
    def create(cls, root, installation, key_id, ledger_id=None):
        ledger = cls(root)
        ledger.root.mkdir(parents=True, exist_ok=True)
        if os.name == "posix":
            os.chmod(ledger.root, 0o700)
        require_new = not ledger.path.exists()
        if require_new:
            state = {
                "version": LEDGER_VERSION,
                "ledger_id": ledger_id or secrets.token_hex(32),
                "created_at": utc_now(),
                "key_id": key_id,
                "installation": dict(installation),
                "registrations": [],
                "operations": [],
                "setup_codes": [],
            }
            protocol.require(protocol.is_hex64(state["ledger_id"]), "ledger id must be 32 random bytes")
            protocol.publish(ledger.path, state)
            if os.name == "posix":
                os.chmod(ledger.path, 0o600)
        return ledger

    def load(self):
        protocol.require(self.path.is_file(), "host ledger missing: run `keygen` first")
        protocol.require(not self.path.is_symlink(), "host ledger must not be a symlink")
        state = protocol.load_json(self.path.read_bytes())
        protocol.require(state.get("version") == LEDGER_VERSION, "unsupported host ledger version")
        protocol.require(protocol.is_hex64(state.get("ledger_id")), "host ledger id corrupted")
        for name in ("installation", "registrations", "operations", "setup_codes"):
            protocol.require(name in state, "host ledger is incomplete")
        return state

    @contextlib.contextmanager
    def locked(self):
        self.root.mkdir(parents=True, exist_ok=True)
        handle = open(self.lock_path, "a+b")
        try:
            _acquire(handle)
            yield
        finally:
            _release(handle)
            handle.close()

    def mutate(self, change):
        """Run `change(state)` under the lock and persist the result atomically."""
        with self.locked():
            state = self.load()
            result = change(state)
            protocol.publish(self.path, state)
            if os.name == "posix":
                os.chmod(self.path, 0o600)
            return result

    def journal(self, kind, **detail):
        record = {"at": utc_now(), "kind": kind}
        record.update({name: _plain(value) for name, value in detail.items()})
        line = protocol.canonical(record) + b"\n"
        with self.locked():
            fresh = not self.journal_path.exists()
            with self.journal_path.open("ab") as handle:
                handle.write(line)
                handle.flush()
                os.fsync(handle.fileno())
            if fresh and os.name == "posix":
                os.chmod(self.journal_path, 0o600)

    # ------------------------------------------------------------ accessors

    def require_installation(self, state, installation):
        recorded = state["installation"]
        for key in protocol.INSTALLATION_KEYS:
            protocol.require(recorded.get(key) == installation.get(key), "host ledger belongs to another installation")

    def registration(self, state, message_digest):
        for record in state["registrations"]:
            if record["digest"] == message_digest:
                return record
        return None

    def committed_registration(self, state, message_digest):
        record = self.registration(state, message_digest)
        protocol.require(record is not None, "unknown old registration digest")
        protocol.require(record["state"] == "COMMITTED", "old registration was never committed")
        return record

    def registrations_for_container(self, document, container_id):
        """A container id may register more than once across restarts; the start time tells them apart."""
        return [record for record in document["registrations"] if record["container_id"] == container_id]

    def registration_by_container(self, document, container_id):
        matches = self.registrations_for_container(document, container_id)
        return matches[-1] if matches else None

    def registration_for_start(self, document, container_id, started_at):
        """The live record for one container start. A refused proposal is history, not a claim."""
        for record in reversed(self.registrations_for_container(document, container_id)):
            if record["started_at"] == started_at and record["state"] != "REFUSED":
                return record
        return None

    def latest_registration(self, state):
        committed = [record for record in state["registrations"] if record["state"] == "COMMITTED"]
        protocol.require(committed, "no committed registration in the host ledger")
        return committed[-1]

    def operation(self, state, operation_id):
        for record in state["operations"]:
            if record["operation_id"] == operation_id:
                return record
        return None

    # ------------------------------------------------------------- mutation

    def touch_registration(self, document, message_digest, **changes):
        record = self.registration(document, message_digest)
        protocol.require(record is not None, "unknown registration digest")
        record.update(changes)
        record["updated_at"] = utc_now()
        return record

    def record_registration(self, document, record):
        """Record one proposal, or hand back the record the same digest already owns.

        A retried command signs the same claim and gets the same digest, so an identical digest
        is the same registration rather than a second one: the record is returned exactly as it
        stands, because the state it carries (possibly COMMITTED) is at least as far along as
        this call and rewriting it would push a finished registration backwards. Only a REFUSED
        proposal is recorded again — a refusal is history, and the retry may be the one that
        succeeds. A live record under the same digest but a different claim is still a conflict.
        """
        same = self.registration(document, record["digest"])
        if same is not None:
            if same["state"] == "REFUSED":
                document["registrations"].remove(same)
            else:
                protocol.require(registration_claim(same) == registration_claim(record),
                                 "registration already recorded")
                return same
        existing = self.registration_for_start(document, record["container_id"], record["started_at"])
        protocol.require(existing is None or existing["digest"] == record["digest"],
                         "this exact container start is already registered under another digest")
        document["registrations"].append(record)
        return record

    def record_operation(self, state, record):
        protocol.require(self.operation(state, record["operation_id"]) is None, "operation already recorded")
        state["operations"].append(record)

    def touch_operation(self, document, operation_id, **changes):
        record = self.operation(document, operation_id)
        protocol.require(record is not None, "unknown maintenance operation")
        record.update(changes)
        record["updated_at"] = utc_now()
        return record

    def note_setup_code(self, state, container_id):
        """Record only that a setup code was issued; the code itself never enters the ledger."""
        for record in state["setup_codes"]:
            if record["container_id"] == container_id:
                raise Rejected("SETUP_CODE_ALREADY_ISSUED")
        state["setup_codes"].append({"container_id": container_id, "issued_at": utc_now()})


def registration_claim(record):
    return tuple(record.get(name) for name in CLAIM_FIELDS)


def _plain(value):
    """Host journal lines are not signed messages, so flags collapse to integers."""
    if isinstance(value, bool):
        return 1 if value else 0
    if isinstance(value, dict):
        return {name: _plain(member) for name, member in value.items()}
    if isinstance(value, (list, tuple)):
        return [_plain(member) for member in value]
    return value


def _acquire(handle):
    if os.name == "posix":
        import fcntl

        fcntl.flock(handle.fileno(), fcntl.LOCK_EX)
    else:  # Windows: only the tests run here; the product host is Linux.
        import msvcrt

        handle.seek(0)
        handle.write(b"0")
        handle.flush()
        handle.seek(0)
        msvcrt.locking(handle.fileno(), msvcrt.LK_LOCK, 1)


def _release(handle):
    if os.name == "posix":
        import fcntl

        fcntl.flock(handle.fileno(), fcntl.LOCK_UN)
    else:
        import msvcrt

        handle.seek(0)
        try:
            msvcrt.locking(handle.fileno(), msvcrt.LK_UNLCK, 1)
        except OSError:
            pass


def new_operation_id():
    return secrets.token_hex(32)


__all__ = ["Ledger", "Rejected", "utc_now", "new_operation_id", "json"]
