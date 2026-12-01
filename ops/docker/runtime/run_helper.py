"""Private production per-run Linux subreaper. Provider stdio is never a control channel."""
import argparse
import ctypes
import hashlib
import hmac
import json
import os
from pathlib import Path
import re
import select
import signal
import socket
import stat
import struct
import subprocess
import sys
import time

DOMAIN = b"agentsmaster-container-helper-v2\n"
MAX_FRAME = 1048576
MAX_CONTROL = 16384
HEX = re.compile(r"[0-9a-f]{64}\Z")
BINDING_FIELDS = {"installation_id", "deployment_id", "storage_id", "restore_epoch", "incarnation",
                  "intent_id", "execution_id", "registration_digest", "epoch", "command_hash"}


def canonical(value):
    return json.dumps(value, ensure_ascii=True, sort_keys=True, separators=(",", ":"), allow_nan=False).encode("ascii")


def pairs(entries):
    result = {}
    for key, value in entries:
        if key in result:
            raise ValueError("duplicate-key")
        result[key] = value
    return result


def decode(raw):
    value = json.loads(raw.decode("ascii"), object_pairs_hook=pairs,
                       parse_constant=lambda _value: (_ for _ in ()).throw(ValueError("nonfinite")))
    if canonical(value) + b"\n" != raw:
        raise ValueError("noncanonical-frame")
    return value


def integer(value, low, high):
    if type(value) is not int or not low <= value <= high:
        raise ValueError("invalid-integer")


def validate_binding(binding):
    if type(binding) is not dict or set(binding) != BINDING_FIELDS:
        raise ValueError("invalid-binding")
    integer(binding["epoch"], 1, 9223372036854775807)
    for key, value in binding.items():
        if key == "epoch":
            continue
        if not isinstance(value, str) or not value or len(value) > (64 if key == "execution_id" else 512):
            raise ValueError("invalid-binding-string")
        if any(ord(char) < 33 or ord(char) > 126 for char in value):
            raise ValueError("invalid-binding-ascii")
        if key in ("registration_digest", "command_hash") and not HEX.fullmatch(value):
            raise ValueError("invalid-digest")


def validate_string(value, nonempty=False):
    if not isinstance(value, str) or "\x00" in value or (nonempty and not value):
        raise ValueError("invalid-launch-string")
    if len(value.encode("utf-8", "strict")) > 65536:
        raise ValueError("oversized-launch-string")


def command_hash(launch):
    if type(launch) is not dict or set(launch) != {"executable", "arguments", "working_directory", "environment"}:
        raise ValueError("invalid-launch")
    validate_string(launch["executable"], True)
    validate_string(launch["working_directory"], True)
    cwd = launch["working_directory"]
    if not os.path.isabs(cwd) or os.path.normpath(cwd) != cwd:
        raise ValueError("invalid-cwd")
    arguments, environment = launch["arguments"], launch["environment"]
    if type(arguments) is not list or len(arguments) > 4096 or type(environment) is not dict or len(environment) > 4096:
        raise ValueError("oversized-launch")
    out = bytearray(b"agentsmaster-launch-spec-v1\n")
    def string(value):
        validate_string(value)
        data = value.encode("utf-8", "strict")
        out.extend(struct.pack(">I", len(data)))
        out.extend(data)
    string(launch["executable"])
    out.extend(struct.pack(">I", len(arguments)))
    for value in arguments:
        string(value)
    string(cwd)
    out.extend(struct.pack(">I", len(environment)))
    for key in sorted(environment, key=lambda value: value.encode("utf-8", "strict")):
        validate_string(key, True)
        if "=" in key:
            raise ValueError("invalid-environment-key")
        string(key)
        string(environment[key])
    return hashlib.sha256(out).hexdigest()


def private_directory(value):
    path = Path(value)
    if not path.is_absolute() or os.path.normpath(str(path)) != str(path):
        raise ValueError("invalid-directory")
    for component in (path, *path.parents):
        info = component.lstat()
        if stat.S_ISLNK(info.st_mode) or not stat.S_ISDIR(info.st_mode):
            raise ValueError("unsafe-directory")
    info = path.stat()
    if info.st_uid != os.getuid() or stat.S_IMODE(info.st_mode) != 0o700:
        raise ValueError("nonprivate-directory")
    return path


def configure_subreaper():
    if sys.platform != "linux" or not hasattr(os, "pidfd_open") or not hasattr(signal, "pidfd_send_signal"):
        raise RuntimeError("unsupported-platform")
    libc = ctypes.CDLL(None, use_errno=True)
    if libc.prctl(36, 1, 0, 0, 0):
        raise OSError(ctypes.get_errno(), "subreaper-setup")
    enabled = ctypes.c_int()
    if libc.prctl(37, ctypes.byref(enabled), 0, 0, 0) or enabled.value != 1:
        raise RuntimeError("subreaper-readback")
    signal.signal(signal.SIGCHLD, signal.SIG_DFL)


class Helper:
    def __init__(self, args):
        configure_subreaper()
        self.state_dir = private_directory(args.state_dir)
        self.socket_dir = private_directory(args.socket_dir)
        self.binding = json.loads(args.binding, object_pairs_hook=pairs)
        validate_binding(self.binding)
        self.path = self.socket_dir / "control.sock"
        if len(os.fsencode(self.path)) > 103:
            raise ValueError("socket-path-too-long")
        if list(self.state_dir.iterdir()) or list(self.socket_dir.iterdir()):
            raise ValueError("stale-directory")
        self.server = socket.socket(socket.AF_UNIX)
        self.server.bind(str(self.path))
        os.chmod(self.path, 0o600)
        self.server.listen(4)
        self.token = None
        self.sequence = -1
        self.launch_closed = False
        self.child = None
        self.root_pid = None
        self.root_exit = None
        self.root_started = None
        self.root_ended = None
        self.reaped = 0
        self.empty = False
        self.failure = None
        self.stopping = None
        self.grace = .25
        self.kill_sent = False
        self.released = False
        self.stdio_closed = False
        signal.signal(signal.SIGTERM, self.on_signal)
        signal.signal(signal.SIGINT, self.on_signal)

    def on_signal(self, _number, _frame):
        self.launch_closed = True
        if self.stopping is None:
            self.stopping = time.monotonic()
        if self.child is None:
            self.close_stdio()

    def close_stdio(self):
        if self.stdio_closed:
            return
        self.stdio_closed = True
        for fd in (0, 1, 2):
            try:
                os.close(fd)
            except OSError:
                pass

    def tick(self):
        if not self.launch_closed or self.failure:
            return
        try:
            while True:
                try:
                    pid, status = os.waitpid(-1, os.WNOHANG)
                except ChildProcessError:
                    self.empty = True
                    return
                if pid == 0:
                    break
                self.reaped += 1
                if pid == self.root_pid:
                    self.root_exit = os.waitstatus_to_exitcode(status)
                    self.root_ended = time.time_ns() // 1000000
                    self.child.returncode = self.root_exit
            if self.stopping is None:
                return
            # Caller's stop budget owns the escalation, not a fixed guess: half the budget for TERM,
            # the rest for KILL, so a workload that handles TERM is not killed after 250ms.
            force = time.monotonic() - self.stopping >= self.grace
            sig = signal.SIGKILL if force else signal.SIGTERM
            children_path = Path("/proc/self/task/%d/children" % os.getpid())
            for text in children_path.read_text("ascii").split():
                pid = int(text)
                try:
                    descriptor = os.pidfd_open(pid)
                except ProcessLookupError:
                    continue
                try:
                    # pidfd pins identity; recheck ancestry after acquiring it before signalling.
                    # No other thread reaps: a still listed child cannot have its PID recycled.
                    if str(pid) in children_path.read_text("ascii").split():
                        signal.pidfd_send_signal(descriptor, sig)
                        self.kill_sent |= force
                except ProcessLookupError:
                    pass
                finally:
                    os.close(descriptor)
        except (OSError, ValueError):
            self.failure = "cleanup-observation-failed"
            self.empty = False

    def snapshot(self, request):
        confirmed = self.launch_closed and self.empty and self.failure is None
        state = "CONFIRMED" if confirmed else "UNCONFIRMED" if self.failure or self.stopping is not None else "RUNNING" if self.child else "WAITING"
        method = None
        if confirmed:
            method = "ALREADY_EXITED" if self.stopping is None or self.root_pid is None else "FORCE_KILL" if self.kill_sent else "TERMINATE"
        return {"protocol": 2, "binding": self.binding, "sequence": request["sequence"], "nonce": request["nonce"],
                "state": state, "no_children": confirmed, "proof": "waitpid-ECHILD" if confirmed else None,
                "root_pid": self.root_pid, "root_exit_code": self.root_exit,
                "root_started_at_ms": self.root_started, "root_ended_at_ms": self.root_ended,
                "reaped_count": self.reaped, "method": method, "reason": self.failure}

    def persist_result(self, raw):
        temporary = self.state_dir / "result.tmp"
        descriptor = os.open(temporary, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600)
        try:
            with os.fdopen(descriptor, "wb") as stream:
                stream.write(raw)
                stream.flush()
                os.fsync(stream.fileno())
            os.replace(temporary, self.state_dir / "result.json")
            directory = os.open(self.state_dir, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
            try:
                os.fsync(directory)
            finally:
                os.close(directory)
        finally:
            if temporary.exists():
                temporary.unlink()

    def handle(self, channel):
        credentials = struct.unpack("3i", channel.getsockopt(socket.SOL_SOCKET, socket.SO_PEERCRED, 12))
        if credentials[1] != os.getuid():
            raise ValueError("wrong-peer-uid")
        channel.settimeout(2)
        raw = bytearray()
        while not raw.endswith(b"\n"):
            part = channel.recv(min(65536, MAX_FRAME + 1 - len(raw)))
            if not part:
                raise ValueError("incomplete-frame")
            raw.extend(part)
            if len(raw) > MAX_FRAME:
                raise ValueError("oversized-frame")
        envelope = decode(bytes(raw))
        if type(envelope) is not dict or set(envelope) != {"payload", "token", "mac"}:
            raise ValueError("invalid-envelope")
        token, mac, request = envelope["token"], envelope["mac"], envelope["payload"]
        if not isinstance(token, str) or not HEX.fullmatch(token) or not isinstance(mac, str) or not HEX.fullmatch(mac):
            raise ValueError("invalid-auth")
        if self.token is not None and not hmac.compare_digest(self.token, token):
            raise ValueError("wrong-token")
        if not hmac.compare_digest(hmac.new(bytes.fromhex(token), DOMAIN + canonical(request), hashlib.sha256).hexdigest(), mac):
            raise ValueError("wrong-mac")
        if type(request) is not dict or set(request) != {"protocol", "binding", "sequence", "nonce", "action", "timeout_ms", "launch"}:
            raise ValueError("invalid-request")
        validate_binding(request["binding"])
        if type(request["protocol"]) is not int or request["protocol"] != 2 or request["binding"] != self.binding:
            raise ValueError("wrong-binding")
        integer(request["sequence"], 0, 9223372036854775807)
        integer(request["timeout_ms"], 0, 30000)
        if request["sequence"] <= self.sequence or not isinstance(request["nonce"], str) or not HEX.fullmatch(request["nonce"]):
            raise ValueError("replayed-request")
        action = request["action"]
        if action not in ("bootstrap", "status", "stop", "release"):
            raise ValueError("invalid-action")
        if action != "bootstrap" and (len(raw) > MAX_CONTROL or request["launch"] is not None):
            raise ValueError("invalid-control-frame")
        if action == "bootstrap":
            if self.token is not None or self.launch_closed or request["sequence"] != 0:
                raise ValueError("bootstrap-closed")
            if command_hash(request["launch"]) != self.binding["command_hash"]:
                raise ValueError("command-mismatch")
        elif self.token is None and action != "stop":
            raise ValueError("not-bootstrapped")
        if action == "release" and not self.empty:
            raise ValueError("not-empty")
        self.token = token
        self.sequence = request["sequence"]
        if action == "bootstrap":
            self.launch_closed = True
            launch = request["launch"]
            environment = os.environ.copy()
            environment.update(launch["environment"])
            try:
                self.child = subprocess.Popen([launch["executable"], *launch["arguments"]], cwd=launch["working_directory"],
                                              env=environment, close_fds=True, start_new_session=True)
                self.root_pid = self.child.pid
                self.root_started = time.time_ns() // 1000000
            except (OSError, ValueError):
                # Helper was submitted; this is never a Java pre-OS refusal.
                pass
            finally:
                self.close_stdio()
        elif action == "stop":
            self.launch_closed = True
            self.grace = min(2.0, max(.05, request["timeout_ms"] / 2000))
            if self.stopping is None:
                self.stopping = time.monotonic()
            if self.child is None:
                self.close_stdio()
            deadline = time.monotonic() + request["timeout_ms"] / 1000
            while True:
                self.tick()
                if self.empty or self.failure or time.monotonic() >= deadline:
                    break
                time.sleep(.01)
        self.tick()
        payload = self.snapshot(request)
        reply = {"payload": payload, "mac": hmac.new(bytes.fromhex(token), DOMAIN + canonical(payload), hashlib.sha256).hexdigest()}
        response = canonical(reply) + b"\n"
        if len(response) > MAX_CONTROL:
            raise ValueError("oversized-response")
        if payload["no_children"]:
            self.persist_result(response)
        channel.sendall(response)
        if action == "release" and payload["no_children"]:
            self.released = True

    def serve(self):
        while not self.released:
            self.tick()
            if not select.select([self.server], [], [], .01)[0]:
                continue
            channel, _ = self.server.accept()
            with channel:
                try:
                    self.handle(channel)
                except (OSError, ValueError, TypeError, KeyError, UnicodeError, OverflowError, RecursionError):
                    # Invalid/lost control never kills the helper or writes into provider stderr.
                    pass
        self.server.close()


def main():
    parser = argparse.ArgumentParser(add_help=False)
    parser.add_argument("--state-dir", required=True)
    parser.add_argument("--socket-dir", required=True)
    parser.add_argument("--binding", required=True)
    args = parser.parse_args()
    Helper(args).serve()


if __name__ == "__main__":
    try:
        main()
    except BaseException:
        os._exit(78)
    os._exit(0)
