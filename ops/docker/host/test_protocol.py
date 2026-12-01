"""Contract tests for the host-side v2 codec.

The strong test is `test_public_fixture_verifies`: the committed fixture in
`protocols/container/fixtures/registration-v2.json` was produced with Python `cryptography`
and independently verified by OpenSSL and by the Java codec. Recomputing its canonical bytes,
its signed bytes and its digest here proves this implementation agrees with both.
"""

from __future__ import annotations

import hashlib
import json
import tempfile
import unittest
from pathlib import Path

import protocol

HERE = Path(__file__).resolve().parent
REPO = HERE.parents[2]
PUBLIC_SCHEMA = REPO / "protocols" / "container" / "protocol-v2.schema.json"
FIXTURE = REPO / "protocols" / "container" / "fixtures" / "registration-v2.json"

EXAMPLE = {
    "installation_id": "fixture-install",
    "deployment_id": "fixture-deployment",
    "storage_id": "fixture-storage",
    "restore_epoch": "a" * 64,
    "operation_id": "b" * 64,
}


def sample_registration(**overrides):
    payload = {
        "version": 2,
        "key_id": "c" * 64,
        "deployment_id": "fixture-deployment",
        "storage_id": "fixture-storage",
        "type": "registration",
        "deployment_epoch": 3,
        "startup_challenge": "d" * 64,
        "app_incarnation": "11111111-2222-3333-4444-555555555555",
        "engine_id": "engine-1",
        "container_id": "e" * 64,
        "started_at": "2026-10-25T16:00:00.123456789Z",
        "host_ledger_id": "f" * 64,
        "restore_epoch": "a" * 64,
        "continuity_digest": "0" * 64,
        "installation_id": "fixture-install",
        "maintenance_mode": "NONE",
    }
    payload.update(overrides)
    return payload


class VendoredSchema(unittest.TestCase):
    def test_vendored_schema_is_byte_identical_to_the_public_contract(self):
        self.assertEqual(PUBLIC_SCHEMA.read_bytes(), (HERE / "protocol-v2.schema.json").read_bytes())

    def test_the_java_classpath_copy_of_the_schema_is_the_same_file(self):
        java_copy = REPO / "backend/persistence/src/main/resources/container/protocol-v2.schema.json"
        self.assertEqual(PUBLIC_SCHEMA.read_bytes(), java_copy.read_bytes())

    def test_the_host_vector_is_the_one_java_verifies(self):
        java_copy = REPO / "backend/persistence/src/test/resources/container/host-maintenance-v2.json"
        self.assertEqual((REPO / "protocols/container/fixtures/host-maintenance-v2.json").read_bytes(),
                         java_copy.read_bytes())


class PublicFixture(unittest.TestCase):
    def setUp(self):
        self.fixture = json.loads(FIXTURE.read_text(encoding="utf-8"))
        self.payload = self.fixture["envelope"]["payload"]

    def test_canonical_bytes_match_the_published_vector(self):
        self.assertEqual(protocol.canonical(self.payload).decode("ascii"), self.fixture["canonical_payload"])

    def test_signed_bytes_match_the_published_vector(self):
        signed = protocol.DOMAIN + protocol.canonical(self.payload)
        self.assertEqual(signed.hex(), self.fixture["signed_bytes_hex"])

    def test_digest_matches_the_published_vector(self):
        self.assertEqual(protocol.digest(self.payload), self.fixture["payload_digest"])

    def test_key_id_matches_the_published_vector(self):
        with tempfile.TemporaryDirectory() as scratch:
            path = Path(scratch) / "public.pem"
            path.write_text(self.fixture["public_key_pem"], encoding="ascii")
            self.assertEqual(protocol.key_id(path), self.payload["key_id"])

    def test_public_fixture_verifies(self):
        with tempfile.TemporaryDirectory() as scratch:
            path = Path(scratch) / "public.pem"
            path.write_text(self.fixture["public_key_pem"], encoding="ascii")
            verified = protocol.verify(self.fixture["envelope"], path)
        self.assertEqual(verified, self.payload)


class CanonicalEncoding(unittest.TestCase):
    def test_keys_are_sorted_without_whitespace(self):
        self.assertEqual(protocol.canonical({"b": 1, "a": "x"}), b'{"a":"x","b":1}')

    def test_control_characters_use_the_short_escapes(self):
        self.assertEqual(protocol.canonical({"a": "x\ny"}), b'{"a":"x\\ny"}')
        self.assertEqual(protocol.canonical({"a": "\x01"}), b'{"a":"\\u0001"}')

    def test_booleans_and_floats_are_not_part_of_the_signed_contract(self):
        with self.assertRaises(protocol.Rejected):
            protocol.canonical({"a": True})
        with self.assertRaises(protocol.Rejected):
            protocol.canonical({"a": 1.5})

    def test_negative_integers_are_refused(self):
        with self.assertRaises(protocol.Rejected):
            protocol.canonical({"a": -1})

    def test_non_ascii_signed_text_is_refused(self):
        with self.assertRaises(protocol.Rejected):
            protocol.canonical({"a": "雪"})

    def test_duplicate_json_fields_are_refused(self):
        with self.assertRaises(protocol.Rejected):
            protocol.load_json(b'{"type":"registration","type":"registration-commit"}')


class Validation(unittest.TestCase):
    def test_a_minimal_registration_is_accepted(self):
        protocol.validate(sample_registration())

    def test_unknown_field_is_refused(self):
        with self.assertRaises(protocol.Rejected):
            protocol.validate(sample_registration(surprise=1))

    def test_missing_required_field_is_refused(self):
        payload = sample_registration()
        del payload["container_id"]
        with self.assertRaises(protocol.Rejected):
            protocol.validate(payload)

    def test_recovery_discriminator_must_match(self):
        payload = sample_registration(maintenance_mode="RECOVERY")
        with self.assertRaises(protocol.Rejected):
            protocol.validate(payload)
        payload.update(operation_id="b" * 64, consumed_proof_digest="c" * 64, consumed_generation=2)
        protocol.validate(payload)

    def test_recovery_fields_are_forbidden_in_none_mode(self):
        payload = sample_registration(operation_id="b" * 64, consumed_proof_digest="c" * 64, consumed_generation=2)
        with self.assertRaises(protocol.Rejected):
            protocol.validate(payload)

    def test_unknown_message_type_is_refused(self):
        payload = sample_registration()
        payload["type"] = "restart-proof-v1"
        with self.assertRaises(protocol.Rejected):
            protocol.validate(payload)


def stop_certificate(intents, coverage=None):
    coverage = coverage or ("EMPTY" if not intents else "NONEMPTY")
    return {
        "version": 2,
        "key_id": "c" * 64,
        "deployment_id": "fixture-deployment",
        "storage_id": "fixture-storage",
        "host_ledger_id": "f" * 64,
        "restore_epoch": "a" * 64,
        "engine_id": "engine-1",
        "type": "stop-certificate",
        "action": "certify-exact-environment-stopped",
        "certificate_id": "9" * 64,
        "evidence_kind": "exact-incarnation-stop",
        "validation_policy": "linux-jvm-pg-v1",
        "old_container_id": "e" * 64,
        "old_started_at": "2026-10-25T16:00:00.000000000Z",
        "old_deployment_epoch": 3,
        "old_registration_digest": "1" * 64,
        "old_intents": intents,
        "old_intent_set_hash": protocol.intent_hash(intents),
        "evidence_hash": "2" * 64,
        "old_app_incarnation": "11111111-2222-3333-4444-555555555555",
        "installation_id": "fixture-install",
        "operation_id": "b" * 64,
        "maintenance_revision": 4,
        "coverage": coverage,
    }


class FrozenSets(unittest.TestCase):
    def intent(self, intent_id, phase="RUNNING", command_hash="7" * 64):
        return {"intent_id": intent_id, "run_id": "run-" + intent_id, "phase": phase, "command_hash": command_hash}

    def test_empty_coverage_is_valid_but_never_a_wildcard(self):
        protocol.validate(stop_certificate([]))

    def test_empty_coverage_with_members_is_refused(self):
        with self.assertRaises(protocol.Rejected):
            protocol.validate(stop_certificate([self.intent("0" * 64)], coverage="EMPTY"))

    def test_nonempty_coverage_without_members_is_refused(self):
        with self.assertRaises(protocol.Rejected):
            protocol.validate(stop_certificate([], coverage="NONEMPTY"))

    def test_reserved_entry_must_carry_a_null_command_hash(self):
        with self.assertRaises(protocol.Rejected):
            protocol.validate(stop_certificate([self.intent("0" * 64, phase="RESERVED", command_hash="7" * 64)]))
        protocol.validate(stop_certificate([self.intent("0" * 64, phase="RESERVED", command_hash=None)]))

    def test_uncertain_entry_must_carry_a_digest(self):
        with self.assertRaises(protocol.Rejected):
            protocol.validate(stop_certificate([self.intent("0" * 64, phase="UNCERTAIN", command_hash=None)]))

    def test_unordered_members_are_refused(self):
        intents = [self.intent("1" * 64), self.intent("0" * 64)]
        with self.assertRaises(protocol.Rejected):
            protocol.validate(stop_certificate(intents))

    def test_duplicate_members_are_refused(self):
        intents = [self.intent("0" * 64), self.intent("0" * 64)]
        with self.assertRaises(protocol.Rejected):
            protocol.validate(stop_certificate(intents))

    def test_set_hash_mismatch_is_refused(self):
        payload = stop_certificate([self.intent("0" * 64)])
        payload["old_intent_set_hash"] = "0" * 64
        with self.assertRaises(protocol.Rejected):
            protocol.validate(payload)


class EvidenceDirectory(unittest.TestCase):
    def test_publish_is_content_addressed_and_idempotent(self):
        with tempfile.TemporaryDirectory() as scratch:
            root = Path(scratch)
            private, public = protocol.generate_key(root / "keys")
            payload = sample_registration(key_id=protocol.key_id(public))
            envelope = protocol.sign(payload, private)
            first = protocol.publish_evidence(root / "evidence", envelope)
            second = protocol.publish_evidence(root / "evidence", envelope)
            self.assertEqual(first, second)
            self.assertTrue((root / "evidence" / (first + ".json")).is_file())
            protocol.read_evidence(root / "evidence", first, public)

    def test_the_same_digest_never_accepts_different_bytes(self):
        with tempfile.TemporaryDirectory() as scratch:
            root = Path(scratch)
            private, public = protocol.generate_key(root / "keys")
            payload = sample_registration(key_id=protocol.key_id(public))
            envelope = protocol.sign(payload, private)
            digest = protocol.publish_evidence(root / "evidence", envelope)
            target = root / "evidence" / (digest + ".json")
            tampered = json.loads(target.read_text(encoding="ascii"))
            tampered["signature"] = "0" * 128
            with self.assertRaises(protocol.Rejected):
                protocol.publish_evidence(root / "evidence", tampered)

    def test_a_changed_signature_is_refused_on_read(self):
        with tempfile.TemporaryDirectory() as scratch:
            root = Path(scratch)
            private, public = protocol.generate_key(root / "keys")
            payload = sample_registration(key_id=protocol.key_id(public))
            envelope = protocol.sign(payload, private)
            digest = protocol.publish_evidence(root / "evidence", envelope)
            target = root / "evidence" / (digest + ".json")
            tampered = json.loads(target.read_text(encoding="ascii"))
            tampered["payload"]["deployment_epoch"] = 4
            target.write_text(json.dumps(tampered, sort_keys=True, separators=(",", ":")), encoding="ascii")
            with self.assertRaises(protocol.Rejected):
                protocol.read_evidence(root / "evidence", digest, public)


class Signing(unittest.TestCase):
    def test_sign_and_verify_round_trip(self):
        with tempfile.TemporaryDirectory() as scratch:
            private, public = protocol.generate_key(Path(scratch) / "keys")
            payload = sample_registration(key_id=protocol.key_id(public))
            envelope = protocol.sign(payload, private)
            self.assertEqual(protocol.verify(envelope, public), payload)

    def test_another_key_is_refused(self):
        with tempfile.TemporaryDirectory() as scratch:
            private, public = protocol.generate_key(Path(scratch) / "keys")
            _, other = protocol.generate_key(Path(scratch) / "other")
            payload = sample_registration(key_id=protocol.key_id(public))
            envelope = protocol.sign(payload, private)
            with self.assertRaises(protocol.Rejected):
                protocol.verify(envelope, other)

    def test_existing_key_material_is_never_overwritten(self):
        with tempfile.TemporaryDirectory() as scratch:
            protocol.generate_key(Path(scratch) / "keys")
            with self.assertRaises(protocol.Rejected):
                protocol.generate_key(Path(scratch) / "keys")


if __name__ == "__main__":
    unittest.main()
