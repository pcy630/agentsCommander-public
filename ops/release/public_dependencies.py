"""Strict public build pins, separate from the private production release ledger."""
from __future__ import annotations

import argparse
import hashlib
import json
from pathlib import Path
import re
import xml.etree.ElementTree as ET

INPUT_PATHS = (
    ".mvn/wrapper/maven-wrapper.properties", "pom.xml",
    "backend/domain/pom.xml", "backend/adapter-api/pom.xml",
    "backend/adapter-codex/pom.xml", "backend/adapter-codebuddy/pom.xml",
    "backend/adapter-dsh/pom.xml",
    "backend/persistence/pom.xml", "backend/runtime/pom.xml",
    "backend/web/pom.xml", "backend/runner/pom.xml",
    "frontend/package.json", "frontend/pnpm-lock.yaml", "contracts/tooling-lock.json",
    "frontend/pnpm-workspace.yaml", "frontend/tools/contracts/package.json",
    "contracts/release-contract.json",
    "protocols/public/manifest.json",
)
LOCK_NAME = "dependencies.lock.json"


class PinError(ValueError):
    pass


def _bytes(root: Path, name: str) -> bytes:
    path = root / name
    if not path.resolve().is_relative_to(root.resolve()):
        raise PinError(f"dependency input escapes source: {name}")
    if any(part.is_symlink() for part in (path, *path.parents) if part != root.parent):
        raise PinError(f"symlink dependency input: {name}")
    try:
        return path.read_bytes()
    except OSError as failure:
        raise PinError(f"dependency input unavailable: {name}") from failure


def snapshot(root: Path, *, schema_version: int, helper_api_version: int) -> dict:
    try:
        project = ET.fromstring(_bytes(root, "pom.xml"))
        version = project.findtext("{http://maven.apache.org/POM/4.0.0}version")
    except ET.ParseError as failure:
        raise PinError("invalid root pom") from failure
    document = {
        "schemaVersion": 1,
        "projectVersion": version,
        "release": {"expectedSchemaVersion": schema_version, "helperApiVersion": helper_api_version},
        "inputs": [{"path": name, "sha256": hashlib.sha256(_bytes(root, name)).hexdigest()}
                   for name in sorted(INPUT_PATHS)],
    }
    _check(document, schema_version, helper_api_version)
    return document


def _pairs(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise PinError(f"duplicate dependency JSON key: {key}")
        result[key] = value
    return result


def _check(document: dict, schema_version: int, helper_api_version: int) -> None:
    if not isinstance(document, dict) or set(document) != {"schemaVersion", "projectVersion", "release", "inputs"}:
        raise PinError("invalid public dependency fields")
    if type(document["schemaVersion"]) is not int or document["schemaVersion"] != 1:
        raise PinError("unsupported public dependency schema")
    version = document["projectVersion"]
    if not isinstance(version, str) or not re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+(?:-[A-Za-z0-9.-]{1,48})?", version):
        raise PinError("invalid public project version")
    release = document["release"]
    expected = {"expectedSchemaVersion": schema_version, "helperApiVersion": helper_api_version}
    if not isinstance(release, dict) or release != expected or any(type(value) is not int for value in release.values()):
        raise PinError("public dependency release contract mismatch")
    inputs = document["inputs"]
    if not isinstance(inputs, list) or len(inputs) != len(INPUT_PATHS):
        raise PinError("public dependency input set mismatch")
    paths = []
    for item in inputs:
        if not isinstance(item, dict) or set(item) != {"path", "sha256"}:
            raise PinError("invalid public dependency input fields")
        name, digest = item["path"], item["sha256"]
        if not isinstance(name, str) or name not in INPUT_PATHS:
            raise PinError("unapproved public dependency input")
        if not isinstance(digest, str) or not re.fullmatch(r"[0-9a-f]{64}", digest):
            raise PinError("invalid dependency SHA256")
        paths.append(name)
    if paths != sorted(INPUT_PATHS):
        raise PinError("public dependency inputs must be exact, unique and sorted")


def validate(path: Path, schema_version: int, helper_api_version: int, source_root: Path | None = None) -> dict:
    try:
        raw = path.read_bytes()
        if len(raw) > 65536:
            raise PinError("public dependency lock too large")
        document = json.loads(raw, object_pairs_hook=_pairs)
    except (OSError, UnicodeError, json.JSONDecodeError) as failure:
        raise PinError("public dependency lock unavailable or invalid") from failure
    _check(document, schema_version, helper_api_version)
    if source_root is not None and document != snapshot(source_root, schema_version=schema_version,
                                                       helper_api_version=helper_api_version):
        raise PinError("public dependency authority drift; regenerate and review dependencies.lock.json")
    return document


def read_release_contract(root: Path) -> dict:
    try:
        contract = json.loads((root / "contracts/release-contract.json").read_bytes(), object_pairs_hook=_pairs)
    except (OSError, UnicodeError, json.JSONDecodeError) as failure:
        raise PinError("public release contract unavailable or invalid") from failure
    if not isinstance(contract, dict) or set(contract) != {
            "schemaVersion", "projectVersion", "expectedSchemaVersion", "helperApiVersion"}:
        raise PinError("invalid public release contract fields")
    if type(contract["schemaVersion"]) is not int or contract["schemaVersion"] != 1 or any(
            type(contract[name]) is not int or contract[name] < 1
            for name in ("expectedSchemaVersion", "helperApiVersion")):
        raise PinError("invalid public release contract version")
    return contract


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[2])
    parser.add_argument("--write", action="store_true", help="write pins for explicit review")
    args = parser.parse_args()
    contract = read_release_contract(args.root)
    schema_version, helper_version = contract["expectedSchemaVersion"], contract["helperApiVersion"]
    path = args.root / LOCK_NAME
    if args.write:
        document = snapshot(args.root, schema_version=schema_version, helper_api_version=helper_version)
        if document["projectVersion"] != contract["projectVersion"]:
            raise PinError("public release project version mismatch")
        path.write_text(json.dumps(document, indent=2) + "\n", encoding="utf-8", newline="\n")
    document = validate(path, schema_version, helper_version, args.root)
    if document["projectVersion"] != contract["projectVersion"]:
        raise PinError("public release project version mismatch")
    print("Public dependency pins match approved build inputs")


if __name__ == "__main__":
    main()
