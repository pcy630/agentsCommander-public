"""Production container evidence v2 for the host maintenance tool.

This is the host-side twin of `dev.agentsmaster.persistence.container.ContainerProofCodec`.
The wire contract is `protocols/container/protocol-v2.schema.json`; a byte-identical copy
lives beside this module because the host tool must run on a machine without the repository.

Rules the two implementations share, and that this module enforces rather than assumes:

* an envelope is exactly `{"payload": …, "signature": …}` and its bytes are the canonical
  encoding of that object (sorted keys, no whitespace, ASCII only, no float/boolean values);
* Ed25519 signs ``agentsmaster-container-proof-v2\\n`` followed by the canonical payload;
* the message digest is SHA-256 over those same bytes, and the key id is SHA-256 over the
  public key's DER SubjectPublicKeyInfo;
* only the five production message types exist. The experimental v1 restart-proof messages
  are not accepted here, and no v1 artifact is ever read as product state.

Signing is delegated to the OpenSSL CLI so the host needs no third-party Python package.
"""

from __future__ import annotations

import hashlib
import json
import os
import re
import secrets
import subprocess
import tempfile
from pathlib import Path

DOMAIN = b"agentsmaster-container-proof-v2\n"
MAX_EVIDENCE_BYTES = 1048576
MAX_INTENTS = 1024
HEX64 = re.compile(r"^[0-9a-f]{64}$")
INSTALLATION_KEYS = ("installation_id", "deployment_id", "storage_id", "restore_epoch")
RECOVERY_FIELDS = ("operation_id", "consumed_proof_digest", "consumed_generation")
OPEN_PHASES = ("RESERVED", "UNCERTAIN", "RUNNING")

SCHEMA = json.loads(Path(__file__).with_name("protocol-v2.schema.json").read_text(encoding="ascii"))


class Rejected(Exception):
    """A precise, operator-readable refusal. Never carries a secret."""


def require(condition, reason):
    if not condition:
        raise Rejected(reason)


def is_hex64(value):
    return isinstance(value, str) and HEX64.fullmatch(value) is not None


def load_json(raw):
    """Parse JSON refusing duplicate keys and non-finite numbers."""

    def pairs(items):
        result = {}
        for key, value in items:
            require(key not in result, "duplicate JSON field")
            result[key] = value
        return result

    def nonfinite(_):
        raise Rejected("nonfinite JSON number")

    try:
        return json.loads(raw, object_pairs_hook=pairs, parse_constant=nonfinite)
    except (ValueError, TypeError) as failure:
        raise Rejected("invalid JSON") from failure


def _write(value, out, depth):
    require(depth <= 16, "JSON depth exceeded")
    if value is None:
        out.append("null")
        return
    if isinstance(value, bool):
        raise Rejected("boolean values are not part of the signed contract")
    if isinstance(value, float):
        raise Rejected("floating point values are not part of the signed contract")
    if isinstance(value, str):
        require(value.isascii(), "non-ASCII signed text")
        out.append(json.dumps(value, ensure_ascii=True))
        return
    if isinstance(value, int):
        require(value >= 0, "negative integer")
        require(value <= 9223372036854775807, "integer exceeds signed 64 bit")
        out.append(str(value))
        return
    if isinstance(value, dict):
        keys = list(value)
        for key in keys:
            require(isinstance(key, str), "non-string object key")
        keys.sort()
        out.append("{")
        for index, key in enumerate(keys):
            if index:
                out.append(",")
            out.append(json.dumps(key, ensure_ascii=True))
            out.append(":")
            _write(value[key], out, depth + 1)
        out.append("}")
        return
    if isinstance(value, (list, tuple)):
        out.append("[")
        for index, item in enumerate(value):
            if index:
                out.append(",")
            _write(item, out, depth + 1)
        out.append("]")
        return
    raise Rejected("unsupported JSON value")


def canonical(value):
    out = []
    _write(value, out, 0)
    encoded = "".join(out).encode("ascii")
    require(len(encoded) <= MAX_EVIDENCE_BYTES, "canonical message exceeds the evidence bound")
    return encoded


def digest(payload):
    return hashlib.sha256(DOMAIN + canonical(payload)).hexdigest()


def intent_hash(items):
    """Set hash: SHA-256 of the canonical array, without a domain prefix."""
    return hashlib.sha256(canonical(items)).hexdigest()


def sha256(raw):
    return hashlib.sha256(raw).hexdigest()


# ---------------------------------------------------------------- validation


def _validate(value, spec):
    kind = spec.get("type")
    if isinstance(kind, list):
        if value is None:
            require("null" in kind, "null not permitted here")
            return
        require("string" in kind, "unsupported union type")
        kind = "string"
    if kind == "object":
        require(isinstance(value, dict), "object required")
        properties = spec["properties"]
        require(set(properties).issuperset(value), "unknown field in signed message")
        require(set(value).issuperset(spec["required"]), "missing required signed field")
        for name, member in value.items():
            _validate(member, properties[name])
    elif kind == "array":
        require(isinstance(value, list), "array required")
        low = spec.get("minItems", 0)
        high = spec.get("maxItems", MAX_INTENTS)
        require(low <= len(value) <= high, "array length out of bounds")
        for item in value:
            _validate(item, spec["items"])
    elif kind == "integer":
        require(type(value) is int, "integer required")
        require(value >= spec.get("minimum", 0), "integer below its minimum")
    elif kind == "string":
        require(isinstance(value, str), "string required")
        require(0 < len(value) <= 512, "string length out of bounds")
        require(value.isascii(), "non-ASCII signed text")
        if "pattern" in spec:
            require(re.fullmatch(spec["pattern"], value) is not None, "string format rejected")
    else:
        raise Rejected("unsupported schema type")
    if "const" in spec:
        require(value == spec["const"], "constant mismatch")
    if "enum" in spec:
        require(value in spec["enum"], "enum mismatch")


def validate(payload):
    require(isinstance(payload, dict), "payload object required")
    definitions = SCHEMA["$defs"]
    require(payload.get("type") in definitions, "unknown production message")
    _validate(payload, definitions[payload["type"]])
    if payload["type"] in ("registration", "registration-commit"):
        recovery = payload["maintenance_mode"] == "RECOVERY"
        for field in RECOVERY_FIELDS:
            require((field in payload) == recovery, "invalid maintenance discriminator")
        return
    items = payload["old_intents"]
    require(items == sorted(items, key=lambda item: item["intent_id"]), "unordered frozen intents")
    require(len({item["intent_id"] for item in items}) == len(items), "duplicate frozen intents")
    require(len({item["run_id"] for item in items}) == len(items), "duplicate frozen runs")
    require(items == [] if payload["coverage"] == "EMPTY" else True, "coverage mismatch")
    require((not items) == (payload["coverage"] == "EMPTY"), "coverage mismatch")
    for item in items:
        require((item.get("command_hash") is None) == (item["phase"] == "RESERVED"), "phase command hash mismatch")
    require(intent_hash(items) == payload["old_intent_set_hash"], "frozen intent set hash mismatch")
    if payload["type"] == "fence-certificate":
        require((payload.get("fenced_app_incarnation") is None) == (payload["evidence_mode"] == "stopped-current"),
                "nullable incarnation is only allowed for stopped-current evidence")


# ------------------------------------------------------------------- signing


def openssl(*args, input=None):
    try:
        completed = subprocess.run(["openssl", *map(str, args)], input=input, capture_output=True, timeout=20, check=False)
    except (OSError, subprocess.TimeoutExpired) as failure:
        raise Rejected("OpenSSL unavailable") from failure
    require(completed.returncode == 0, "OpenSSL operation rejected")
    return completed.stdout


def generate_key(directory):
    """Create Ed25519 material in `directory` (0700). Refuses to overwrite existing keys."""
    directory = Path(directory)
    private = directory / "signing.key.pem"
    public = directory / "trusted.pub.pem"
    require(not private.exists() and not public.exists(), "signing key already exists")
    directory.mkdir(parents=True, exist_ok=True)
    if os.name == "posix":
        os.chmod(directory, 0o700)
    openssl("genpkey", "-algorithm", "ED25519", "-out", private)
    if os.name == "posix":
        os.chmod(private, 0o600)
    openssl("pkey", "-in", private, "-pubout", "-out", public)
    if os.name == "posix":
        os.chmod(public, 0o644)
    return private, public


def key_id(public):
    return sha256(openssl("pkey", "-pubin", "-in", public, "-outform", "DER"))


def sign(payload, private):
    validate(payload)
    message = DOMAIN + canonical(payload)
    require(len(message) <= MAX_EVIDENCE_BYTES, "message exceeds the evidence bound")
    # `pkeyutl -sign -rawin` needs a seekable input on OpenSSL 3.0, so the message goes to a file.
    with tempfile.TemporaryDirectory() as scratch:
        path = Path(scratch) / "message"
        path.write_bytes(message)
        signature = openssl("pkeyutl", "-sign", "-rawin", "-inkey", private, "-in", path)
    require(len(signature) == 64, "unexpected signature length")
    return {"payload": payload, "signature": signature.hex()}


def verify(envelope, public):
    """Verify one envelope; returns the payload. Byte equality with its canonical form is required."""
    require(isinstance(envelope, dict) and set(envelope) == {"payload", "signature"}, "invalid envelope")
    require(envelope["payload"] is not None, "payload required")
    payload = envelope["payload"]
    validate(payload)
    signature = envelope["signature"]
    require(isinstance(signature, str) and re.fullmatch(r"[0-9a-f]{128}", signature) is not None,
            "invalid signature encoding")
    require(payload["key_id"] == key_id(public), "wrong key id")
    with tempfile.TemporaryDirectory() as scratch:
        message = Path(scratch) / "message"
        signature_file = Path(scratch) / "signature"
        message.write_bytes(DOMAIN + canonical(payload))
        signature_file.write_bytes(bytes.fromhex(signature))
        openssl("pkeyutl", "-verify", "-rawin", "-pubin", "-inkey", public, "-in", message, "-sigfile", signature_file)
    return payload


def envelope_size(envelope):
    return len(canonical(envelope))


# ------------------------------------------------------------------ evidence


def publish(path, value):
    """Atomically write one canonical file and fsync it and its directory."""
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    temporary = path.with_name(path.name + "." + secrets.token_hex(8) + ".tmp")
    with temporary.open("xb") as handle:
        handle.write(canonical(value))
        handle.flush()
        os.fsync(handle.fileno())
    os.replace(temporary, path)
    _fsync_directory(path.parent)
    return path


def publish_evidence(evidence_root, envelope):
    """Write `evidence_root/<digest>.json` and return the digest the app must be given."""
    payload = envelope["payload"]
    require(set(envelope) == {"payload", "signature"}, "invalid envelope")
    return _publish_evidence(evidence_root, canonical(envelope), digest(payload))


def publish_evidence_bytes(evidence_root, raw):
    """Publish raw envelope bytes that were already validated; digest is recomputed, never trusted."""
    envelope = load_json(raw)
    return _publish_evidence(evidence_root, raw, digest(envelope["payload"]))


def _publish_evidence(evidence_root, raw, message_digest):
    root = Path(evidence_root)
    require(is_hex64(message_digest), "evidence digest required")
    require(len(raw) <= MAX_EVIDENCE_BYTES, "evidence exceeds the bound")
    root.mkdir(parents=True, exist_ok=True)
    target = root / (message_digest + ".json")
    if target.exists():
        require(target.read_bytes() == raw, "evidence digest already holds different bytes")
        return message_digest
    temporary = root / (message_digest + "." + secrets.token_hex(8) + ".tmp")
    with temporary.open("xb") as handle:
        handle.write(raw)
        handle.flush()
        os.fsync(handle.fileno())
    if os.name == "posix":
        os.chmod(temporary, 0o644)
    os.replace(temporary, target)
    _fsync_directory(root)
    return message_digest


def read_evidence(evidence_root, message_digest, public):
    root = Path(evidence_root)
    require(is_hex64(message_digest), "full evidence digest required")
    target = root / (message_digest + ".json")
    require(target.is_file(), "evidence file missing")
    raw = target.read_bytes()
    require(len(raw) <= MAX_EVIDENCE_BYTES, "evidence exceeds the bound")
    envelope = load_json(raw)
    payload = verify(envelope, public)
    require(digest(payload) == message_digest, "evidence filename digest mismatch")
    return envelope


def _fsync_directory(path):
    if os.name != "posix":
        return
    descriptor = os.open(path, os.O_RDONLY)
    try:
        os.fsync(descriptor)
    finally:
        os.close(descriptor)
