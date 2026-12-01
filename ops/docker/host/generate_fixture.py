"""Regenerate `protocols/container/fixtures/host-maintenance-v2.json`.

The fixture is the reverse direction of `registration-v2.json`: that one was produced with
Python `cryptography` and checked by OpenSSL and Java; this one is produced by *this* host
tool and is checked by `ContainerProofCodecTest` in Java. Together they pin the encoding from
both sides.

The key is ephemeral: it is created in a temporary directory, used once, and discarded. The
fixture therefore contains no usable signing material and describes no real deployment. Run it
only when the encoding intentionally changes, and review the diff.

    python ops/docker/host/generate_fixture.py
"""

from __future__ import annotations

import json
import tempfile
from pathlib import Path

import protocol

FIXTURE = Path(__file__).resolve().parents[3] / "protocols" / "container" / "fixtures" / "host-maintenance-v2.json"

PAYLOAD = {
    "version": 2,
    "key_id": "0" * 64,
    "deployment_id": "fixture-deployment",
    "storage_id": "fixture-storage",
    "type": "registration",
    "deployment_epoch": 7,
    "startup_challenge": "5" * 64,
    "app_incarnation": "0f9a1f4e-1d6b-4f6a-9a1e-2b3c4d5e6f70",
    "engine_id": "fixture-engine",
    "container_id": "1" * 64,
    "started_at": "2026-10-25T20:00:00.000000000Z",
    "host_ledger_id": "2" * 64,
    "restore_epoch": "3" * 64,
    "continuity_digest": "4" * 64,
    "installation_id": "fixture-install",
    "maintenance_mode": "NONE",
}


def build():
    with tempfile.TemporaryDirectory() as scratch:
        private, public = protocol.generate_key(Path(scratch) / "keys")
        payload = dict(PAYLOAD)
        payload["key_id"] = protocol.key_id(public)
        envelope = protocol.sign(payload, private)
        return {
            "producer": "ops/docker/host/protocol.py (Ed25519 via OpenSSL 3.5)",
            "note": "Ephemeral key, discarded after generation. No signing material is stored. "
                    "Verified in Java by ContainerProofCodecTest.",
            "public_key_pem": public.read_text(encoding="ascii"),
            "public_key_spki_der_hex": protocol.openssl("pkey", "-pubin", "-in", public, "-outform", "DER").hex(),
            "canonical_payload": protocol.canonical(payload).decode("ascii"),
            "signed_bytes_hex": (protocol.DOMAIN + protocol.canonical(payload)).hex(),
            "payload_digest": protocol.digest(payload),
            "envelope": envelope,
        }


if __name__ == "__main__":
    body = build()
    FIXTURE.write_text(json.dumps(body, indent=2, sort_keys=True) + "\n", encoding="utf-8")
    print("wrote", FIXTURE)
    print("payload_digest", body["payload_digest"])
