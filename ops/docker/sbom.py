"""Inventory one built image and check that its licence material is actually inside it.

The input is an image reference, not a repository: the point of R9 is that the *shipped bytes*
are accounted for. So every fact here is read out of a container started from that image —
the OS package list, the vendored JARs inside the fat jar, the npm tree the CLIs were installed
from, and the notice files themselves.

A component that is redistributed without its licence text is a blocker, so `collect` refuses
when a required notice is missing instead of listing it as a gap in a report nobody reads.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import sys
from pathlib import Path

APP_JAR = "/opt/agentsmaster/app/app.jar"
CLI_ROOT = "/opt/cli"
NOTICES = "/opt/agentsmaster/licenses"
IMAGE_NOTICES = "/opt/notices"

# Every name here must exist inside the image. The two Ratatui texts are distinct works with
# distinct MIT text, so they are two entries rather than one component name; the qrcode notice is
# the frontend's only third-party runtime dependency with a retained text. They are listed
# explicitly so a build that stops copying one fails here rather than in a later review.
REQUIRED_NOTICES = (
    "THIRD_PARTY_NOTICES.md",
    "LICENSE",
    "NOTICE",
    "qrcode-LICENSE.txt",
    "ratatui-LICENSE",
    "ratatui-macros-LICENSE",
)

# The pinned agent CLIs are redistributed as their own npm packages, so their licence text travels
# inside the installed tree instead of `licenses/`. The DSH pair is the provider this release adds:
# inspecting the tree is the only version-independent way to check the shipped bytes, because the
# package versions move with `ops/docker/probe/cli_compat/pins.json`.
REQUIRED_CLI_LICENSES = (
    CLI_ROOT + "/node_modules/@deepseek-ai/dsh/LICENSE",
    CLI_ROOT + "/node_modules/@deepseek-ai/dsh-acp/LICENSE",
)
# The harness the console drives; a tree without them would install cleanly and fail on first use.
REQUIRED_CLI_PACKAGES = ("@deepseek-ai/dsh", "@deepseek-ai/dsh-acp", "@agentclientprotocol/sdk")

FORMAT = 1

# The runtime image ships a JRE and python3 (the install stages are python), but no `unzip` and no
# `jar`: a release image must not grow a packaging tool just so an inventory can be taken. Reading
# the archive with the interpreter that is already there is the only version of this that works
# against the shipped bytes rather than against an assumption about them.
LIST_JARS = (
    "import sys, zipfile\n"
    "with zipfile.ZipFile(sys.argv[1]) as archive:\n"
    "    print('\\n'.join(n for n in archive.namelist()"
    " if n.startswith('BOOT-INF/lib/') and n.endswith('.jar')))\n"
)


class Rejected(Exception):
    pass


def require(condition, reason):
    if not condition:
        raise Rejected(reason)


def collect(image, out, run=None):
    out = Path(out)
    out.mkdir(parents=True, exist_ok=True)
    run = run or _docker_run

    packages = parse_dpkg(run(image, ["dpkg-query", "-W", "-f=${Package}\t${Version}\t${Source}\n"]))
    require(packages, "the image reports no OS packages; the inventory would be empty")

    jars = run(image, ["python3", "-c", LIST_JARS, APP_JAR])
    libraries = parse_jars(jars)
    require(libraries, "the application jar reports no bundled libraries")

    npm = _json_or_empty(run(image, ["cat", CLI_ROOT + "/package-lock.json"]))
    npm_packages = parse_npm(npm)
    require(npm_packages, "the CLI tree reports no npm packages")

    present = sorted(name for name in run(image, ["ls", NOTICES]).split("\n") if name.strip())
    missing = [name for name in REQUIRED_NOTICES if name not in present]
    if missing:
        raise Rejected("licence material is missing from the image: " + ",".join(missing))

    # The redistributed CLIs carry their own licence text inside the installed tree.
    cli_present = []
    for path in REQUIRED_CLI_LICENSES:
        try:
            content = run(image, ["cat", path])
        except Rejected as failure:
            raise Rejected("CLI licence text is missing from the image: " + path) from failure
        if len(content.strip()) < 32:
            raise Rejected("CLI licence text is empty in the image: " + path)
        cli_present.append(path)
    absent_packages = [name for name in REQUIRED_CLI_PACKAGES if name not in npm_packages]
    if absent_packages:
        raise Rejected("the CLI inventory is missing a launched package: " + ",".join(absent_packages))

    sbom = {
        "format": FORMAT,
        "image": image,
        "components": {
            "os": packages,
            "jars": libraries,
            "npm": npm_packages,
        },
        "notices": {"root": NOTICES, "present": present, "cli_licenses": sorted(cli_present)},
    }
    body = out / "sbom.json"
    body.write_text(json.dumps(sbom, indent=2, sort_keys=True) + "\n", encoding="utf-8")
    digests = []
    for path in sorted(out.glob("*")):
        if path.is_file() and path.name != "SHA256SUMS":
            digests.append((hashlib.sha256(path.read_bytes()).hexdigest(), path.name))
    (out / "SHA256SUMS").write_text("".join(f"{digest}  {name}\n" for digest, name in digests), encoding="utf-8")
    return sbom, body


def verify(sbom_path):
    body = json.loads(Path(sbom_path).read_text(encoding="utf-8"))
    require(body.get("format") == FORMAT, "unsupported SBOM format")
    for section in ("os", "jars", "npm"):
        require(body.get("components", {}).get(section), "SBOM section is empty: " + section)
    present = body.get("notices", {}).get("present", [])
    missing = [name for name in REQUIRED_NOTICES if name not in present]
    require(not missing, "SBOM lists a component whose licence text was not shipped: " + ",".join(missing))
    cli = body.get("notices", {}).get("cli_licenses", [])
    missing_cli = [path for path in REQUIRED_CLI_LICENSES if path not in cli]
    require(not missing_cli, "SBOM does not record the shipped CLI licence text: " + ",".join(missing_cli))
    absent = [name for name in REQUIRED_CLI_PACKAGES if name not in body.get("components", {}).get("npm", {})]
    require(not absent, "SBOM does not inventory a launched CLI package: " + ",".join(absent))
    return body


def parse_dpkg(text):
    found = {}
    for line in text.splitlines():
        parts = line.split("\t")
        if len(parts) < 2 or not parts[0].strip():
            continue
        found[parts[0].strip()] = {"version": parts[1].strip(),
                                   "source": (parts[2].strip() if len(parts) > 2 else parts[0].strip())}
    return dict(sorted(found.items()))


def parse_jars(text):
    found = {}
    for line in text.splitlines():
        name = line.strip()
        if not name.endswith(".jar"):
            continue
        base = name.rsplit("/", 1)[-1][: -len(".jar")]
        version = ""
        for separator in ("-", "_"):
            candidate = base.rsplit(separator, 1)
            if len(candidate) == 2 and candidate[1][:1].isdigit():
                version = candidate[1]
                break
        found[name] = {"artifact": base[: -len(version) - 1] if version else base, "version": version}
    return dict(sorted(found.items()))


def parse_npm(lock):
    found = {}
    for location, entry in (lock.get("packages") or {}).items():
        if not location or not isinstance(entry, dict) or "version" not in entry:
            continue
        name = entry.get("name") or location.rsplit("node_modules/", 1)[-1]
        found[name] = {"version": entry.get("version"), "resolved": entry.get("resolved"),
                       "license": entry.get("license")}
    return dict(sorted(found.items()))


def _json_or_empty(text):
    try:
        return json.loads(text) if text.strip() else {}
    except ValueError:
        return {}


def _docker_run(image, argv):
    import subprocess

    completed = subprocess.run(["docker", "run", "--rm", "--entrypoint", "", image, *argv],
                               capture_output=True, text=True, check=False)
    if completed.returncode != 0:
        raise Rejected("image command failed: " + " ".join(argv[:2]))
    return completed.stdout


def emit(body):
    sys.stdout.write(json.dumps(body, sort_keys=True, separators=(",", ":"), ensure_ascii=True) + "\n")


def build_parser():
    parser = argparse.ArgumentParser(prog="sbom.py", description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)
    make = sub.add_parser("collect")
    make.add_argument("--image", required=True)
    make.add_argument("--out", required=True)
    check = sub.add_parser("verify")
    check.add_argument("--sbom", required=True)
    return parser


def main(argv):
    arguments = build_parser().parse_args(argv)
    try:
        if arguments.command == "collect":
            body, path = collect(arguments.image, arguments.out)
            emit({"result": "OK", "command": "collect", "sbom": str(path),
                  "os": len(body["components"]["os"]), "jars": len(body["components"]["jars"]),
                  "npm": len(body["components"]["npm"])})
        else:
            body = verify(arguments.sbom)
            emit({"result": "OK", "command": "verify", "image": body["image"]})
    except (Rejected, OSError, json.JSONDecodeError) as failure:
        emit({"result": "REFUSED", "reason": str(failure) or "REFUSED"})
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
