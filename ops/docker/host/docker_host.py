"""Narrow Docker CLI surface used by the host maintenance tool.

The host tool never talks to the daemon API directly and never executes anything inside the
managed container. It only needs three facts — the daemon identity, one container's exact
identity, and that the container actually stopped — so this module exposes exactly those.

A missing object, an unreachable daemon or a changed identity is *unknown*, never "stopped":
the callers in `host_maintenance` refuse to sign a certificate on anything weaker than a
before/after pair with an identical container id and start timestamp.
"""

from __future__ import annotations

import datetime as _datetime
import json
import re
import subprocess

import protocol

STARTED_AT = re.compile(r"^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9:.]+Z$")
CONTAINER_ID = re.compile(r"^[0-9a-f]{64}$")
STOPPED_STATUS = ("exited", "created", "dead")


# One refusal type across the tool: callers catch `protocol.Rejected`.
Rejected = protocol.Rejected


class Observation:
    """One `docker inspect` snapshot, reduced to the fields a certificate may name."""

    __slots__ = ("container_id", "started_at", "running", "status", "restart_count", "image", "name", "pid")

    def __init__(self, container_id, started_at, running, status, restart_count, image, name, pid):
        self.container_id = container_id
        self.started_at = started_at
        self.running = running
        self.status = status
        self.restart_count = restart_count
        self.image = image
        self.name = name
        self.pid = pid

    def as_dict(self):
        return {
            "containerId": self.container_id,
            "startedAt": self.started_at,
            "running": 1 if self.running else 0,
            "status": self.status,
            "restartCount": self.restart_count,
            "image": self.image,
            "name": self.name,
            "pid": self.pid,
        }


class Docker:
    def __init__(self, run=None, binary="docker", timeout=120):
        self._binary = binary
        self._timeout = timeout
        self._run = run or self._default_run
        self._engine = None

    # ---------------------------------------------------------------- plumbing

    def _default_run(self, args, timeout=None):
        try:
            completed = subprocess.run(
                [self._binary, *args],
                capture_output=True,
                text=True,
                timeout=timeout or self._timeout,
                check=False,
            )
        except (OSError, subprocess.TimeoutExpired) as failure:
            raise Rejected("DOCKER_UNAVAILABLE") from failure
        return completed.returncode, completed.stdout, completed.stderr

    def _checked(self, args, timeout=None):
        code, out, err = self._run(args, timeout)
        protocol.require(code == 0, "DOCKER_COMMAND_FAILED " + _first_line(err))
        return out

    # ------------------------------------------------------------------ engine

    def engine_id(self):
        """A stable identity for the daemon that owns the container, so continuity is checkable."""
        if self._engine:
            return self._engine
        raw = self._checked(["info", "--format", "{{json .}}"])
        try:
            info = json.loads(raw)
        except ValueError as failure:
            raise Rejected("DOCKER_INFO_UNREADABLE") from failure
        identity = info.get("ID") or ""
        if not re.fullmatch(r"[0-9A-Za-z:_.-]{1,512}", identity or ""):
            seed = "|".join(str(info.get(key, "")) for key in ("Name", "ServerVersion", "DockerRootDir", "OperatingSystem"))
            protocol.require(seed.strip("|"), "DOCKER_IDENTITY_UNAVAILABLE")
            identity = "derived-" + protocol.sha256(seed.encode("utf-8"))
        self._engine = identity
        return identity

    # --------------------------------------------------------------- container

    def inspect(self, container):
        """Return an `Observation`, or None when the daemon does not know the object."""
        code, out, err = self._run(["inspect", "--type", "container", container])
        if code != 0:
            if "no such" in (err or "").lower() or "not found" in (err or "").lower():
                return None
            raise Rejected("DOCKER_INSPECT_FAILED " + _first_line(err))
        try:
            documents = json.loads(out)
        except ValueError as failure:
            raise Rejected("DOCKER_INSPECT_UNREADABLE") from failure
        protocol.require(isinstance(documents, list) and len(documents) == 1, "DOCKER_INSPECT_UNEXPECTED")
        return observation(documents[0])

    def stop(self, container, grace=30):
        code, out, err = self._run(["stop", "--time", str(int(grace)), container], timeout=int(grace) + 60)
        protocol.require(code == 0, "DOCKER_STOP_FAILED " + _first_line(err))
        return out.strip()

    def image_reference(self, container):
        code, out, err = self._run(["inspect", "--type", "container", "--format", "{{.Config.Image}}", container])
        protocol.require(code == 0, "DOCKER_INSPECT_FAILED " + _first_line(err))
        return out.strip()


def observation(document):
    """Reduce one inspect document; refuses a container id or timestamp that cannot be signed."""
    protocol.require(isinstance(document, dict), "DOCKER_INSPECT_UNEXPECTED")
    container_id = document.get("Id") or ""
    protocol.require(CONTAINER_ID.fullmatch(container_id) is not None, "DOCKER_CONTAINER_ID_INVALID")
    state = document.get("State") or {}
    started_at = state.get("StartedAt") or ""
    protocol.require(STARTED_AT.fullmatch(started_at) is not None, "DOCKER_STARTED_AT_INVALID")
    protocol.require(started_at.startswith("0001-") is False, "DOCKER_NEVER_STARTED")
    config = document.get("Config") or {}
    return Observation(
        container_id=container_id,
        started_at=started_at,
        running=bool(state.get("Running")),
        status=str(state.get("Status") or ""),
        restart_count=int(document.get("RestartCount") or 0),
        image=str(config.get("Image") or ""),
        name=str(document.get("Name") or "").lstrip("/"),
        pid=int(state.get("Pid") or 0),
    )


def continuity_digest(engine_id, container_id):
    """Bind the daemon and the container: a same-id restart keeps this digest, a new daemon does not."""
    return protocol.sha256(protocol.canonical({"container_id": container_id, "engine_id": engine_id}))


def require_exact_stop(before, after):
    """The only stop shape this tool will sign: same identity, now not running."""
    protocol.require(before is not None, "STOP_TARGET_UNKNOWN")
    protocol.require(after is not None, "STOP_TARGET_VANISHED")
    protocol.require(before.container_id == after.container_id, "STOP_TARGET_REPLACED")
    protocol.require(before.started_at == after.started_at, "STOP_TARGET_RESTARTED")
    protocol.require(before.running, "STOP_TARGET_WAS_NOT_RUNNING_BEFORE")
    protocol.require(not after.running, "STOP_TARGET_STILL_RUNNING")
    protocol.require(after.status in STOPPED_STATUS, "STOP_TARGET_STATUS_UNSUPPORTED " + after.status)


def utc_now():
    return _datetime.datetime.now(_datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%S.%fZ")


def _first_line(text):
    line = (text or "").strip().splitlines()
    return line[0][:200] if line else "no detail"
