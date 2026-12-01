"""Immutable host observations.

Every fact the host signs is first written here as a content-addressed record: the file name
is the SHA-256 of the record's canonical bytes, and that digest is what a certificate carries
as ``evidence_hash``. A record is created exactly once and never rewritten, so a certificate
can always be re-checked against the bytes that produced it.

Observations are host-side only. They are not published into the app's evidence directory:
the app reads signed envelopes, never host bookkeeping.
"""

from __future__ import annotations

import os
import secrets
from pathlib import Path

import protocol


# One refusal type across the tool: callers catch `protocol.Rejected`.
Rejected = protocol.Rejected


class ObservationJournal:
    def __init__(self, root):
        self.root = Path(root)
        self.records = self.root / "observations"
        self.index = self.records / "index.jsonl"

    def record(self, kind, payload):
        """Persist one observation and return its digest."""
        protocol.require(isinstance(kind, str) and 0 < len(kind) <= 64 and kind.isascii(), "observation kind required")
        protocol.require(isinstance(payload, dict), "observation payload object required")
        body = {"version": 1, "kind": kind, "at": _now(), "payload": payload}
        raw = protocol.canonical(body)
        digest = protocol.sha256(raw)
        self.records.mkdir(parents=True, exist_ok=True)
        if os.name == "posix":
            os.chmod(self.records, 0o700)
        target = self.records / (digest + ".json")
        if target.exists():
            protocol.require(target.read_bytes() == raw, "observation digest collision")
            return digest
        temporary = self.records / (digest + "." + secrets.token_hex(8) + ".tmp")
        with temporary.open("xb") as handle:
            handle.write(raw)
            handle.flush()
            os.fsync(handle.fileno())
        if os.name == "posix":
            os.chmod(temporary, 0o600)
        os.replace(temporary, target)
        with self.index.open("ab") as handle:
            handle.write(protocol.canonical({"at": body["at"], "digest": digest, "kind": kind}) + b"\n")
            handle.flush()
            os.fsync(handle.fileno())
        if os.name == "posix":
            os.chmod(self.index, 0o600)
        return digest

    def read(self, digest):
        protocol.require(protocol.is_hex64(digest), "observation digest required")
        target = self.records / (digest + ".json")
        protocol.require(target.is_file(), "observation missing")
        raw = target.read_bytes()
        protocol.require(protocol.sha256(raw) == digest, "observation bytes changed")
        return protocol.load_json(raw)

    def digests(self):
        if not self.records.is_dir():
            return []
        return sorted(path.stem for path in self.records.glob("*.json"))


def _now():
    import datetime as _datetime

    return _datetime.datetime.now(_datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%S.%fZ")
