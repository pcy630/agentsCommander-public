"""Real Linux transport/process tests for the production per-run helper."""
import hashlib
import hmac
import json
import os
from pathlib import Path
import select
import signal
import socket
import struct
import subprocess
import sys
import tempfile
import time
import unittest

HELPER = Path(__file__).with_name("run_helper.py")
DOMAIN = b"agentsmaster-container-helper-v2\n"


def canonical(value):
    return json.dumps(value, ensure_ascii=True, sort_keys=True, separators=(",", ":"), allow_nan=False).encode("ascii")


def launch_hash(launch):
    out = bytearray(b"agentsmaster-launch-spec-v1\n")
    def string(value):
        data = value.encode("utf-8", "strict")
        out.extend(struct.pack(">I", len(data)))
        out.extend(data)
    string(launch["executable"])
    out.extend(struct.pack(">I", len(launch["arguments"])))
    for value in launch["arguments"]:
        string(value)
    string(launch["working_directory"])
    entries = sorted(launch["environment"].items(), key=lambda item: item[0].encode("utf-8"))
    out.extend(struct.pack(">I", len(entries)))
    for key, value in entries:
        string(key)
        string(value)
    return hashlib.sha256(out).hexdigest()


@unittest.skipUnless(sys.platform == "linux", "requires actual Linux subreaper/pidfd/Unix sockets")
class HelperTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory(prefix="t18-")
        self.root = Path(self.directory.name)
        self.runs = []

    def tearDown(self):
        for run in self.runs:
            process = run["process"]
            if process.poll() is None:
                try:
                    self.request(run, "stop", timeout=1500)
                    self.request(run, "release")
                except (OSError, ValueError, AssertionError):
                    process.kill()
                try:
                    process.wait(timeout=3)
                except subprocess.TimeoutExpired:
                    process.kill()
                    process.wait(timeout=3)
            for stream in (process.stdin, process.stdout, process.stderr):
                stream.close()
        self.directory.cleanup()

    def start(self, code="pass", environment=None, arguments=(), binding_overrides=None):
        number = len(self.runs)
        state, sockets = self.root / ("s" + str(number)), self.root / ("u" + str(number))
        state.mkdir(mode=0o700)
        sockets.mkdir(mode=0o700)
        launch = {"executable": sys.executable, "arguments": ["-c", code, *arguments],
                  "working_directory": str(self.root), "environment": environment or {}}
        binding = {"installation_id": "install", "deployment_id": "deploy", "storage_id": "storage",
                   "restore_epoch": "restore", "incarnation": "incarnation", "intent_id": "%064x" % (number + 1),
                   "execution_id": "catalog-test-" + str(number), "registration_digest": "a" * 64,
                   "epoch": 1, "command_hash": launch_hash(launch)}
        binding.update(binding_overrides or {})
        process = subprocess.Popen([sys.executable, "-I", str(HELPER), "--state-dir", str(state),
                                    "--socket-dir", str(sockets), "--binding", canonical(binding).decode()],
                                   stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        run = {"process": process, "state": state, "socket": sockets / "control.sock", "launch": launch,
               "binding": binding, "token": os.urandom(32).hex(), "sequence": 0}
        self.runs.append(run)
        deadline = time.monotonic() + 3
        while not run["socket"].exists() and process.poll() is None and time.monotonic() < deadline:
            time.sleep(.01)
        self.assertIsNone(process.poll(), "waiting helper must stay alive before bootstrap")
        self.assertTrue(run["socket"].exists(), "helper must expose a private bootstrap socket")
        return run

    def request(self, run, action, timeout=0, launch=None, mutation=None):
        nonce = os.urandom(32).hex()
        payload = {"protocol": 2, "binding": run["binding"], "sequence": run["sequence"], "nonce": nonce,
                   "action": action, "timeout_ms": timeout, "launch": launch}
        run["sequence"] += 1
        envelope = {"payload": payload, "token": run["token"],
                    "mac": hmac.new(bytes.fromhex(run["token"]), DOMAIN + canonical(payload), hashlib.sha256).hexdigest()}
        if mutation:
            mutation(envelope)
        with socket.socket(socket.AF_UNIX) as channel:
            channel.settimeout(4)
            channel.connect(str(run["socket"]))
            channel.sendall(canonical(envelope) + b"\n")
            raw = b""
            while not raw.endswith(b"\n"):
                part = channel.recv(16384)
                if not part:
                    raise ValueError("helper rejected request")
                raw += part
                self.assertLessEqual(len(raw), 16384)
        reply = json.loads(raw)
        expected = hmac.new(bytes.fromhex(run["token"]), DOMAIN + canonical(reply["payload"]), hashlib.sha256).hexdigest()
        self.assertTrue(hmac.compare_digest(expected, reply["mac"]))
        result = reply["payload"]
        self.assertEqual((result["nonce"], result["sequence"], result["binding"]), (nonce, payload["sequence"], run["binding"]))
        return result

    def bootstrap(self, run):
        return self.request(run, "bootstrap", launch=run["launch"])

    def until_confirmed(self, run):
        deadline = time.monotonic() + 3
        while time.monotonic() < deadline:
            result = self.request(run, "status")
            if result["no_children"]:
                return result
            time.sleep(.01)
        self.fail("helper never observed ECHILD")

    def test_waiting_does_not_confirm_until_stop_closes_launch(self):
        run = self.start("open('late', 'w').write('bad')")
        self.assertFalse((run["state"] / "result.json").exists())
        result = self.request(run, "stop", timeout=1000)
        self.assertEqual((result["state"], result["no_children"], result["root_pid"]), ("CONFIRMED", True, None))
        with self.assertRaises(ValueError):
            self.bootstrap(run)
        self.assertFalse((self.root / "late").exists())

    def test_binary_stdio_and_natural_eof_before_release(self):
        run = self.start("import os,sys; d=sys.stdin.buffer.read(); os.write(1,d); os.write(2,b'\\x00\\xfferr')")
        self.bootstrap(run)
        process = run["process"]
        payload = bytes(range(256)) * 256
        # concurrent drain permits payload larger than pipe capacity (real backpressure).
        import threading
        out, err = [], []
        readers = [threading.Thread(target=lambda: out.append(process.stdout.read())),
                   threading.Thread(target=lambda: err.append(process.stderr.read()))]
        for reader in readers:
            reader.start()
        process.stdin.write(payload)
        process.stdin.close()
        for reader in readers:
            reader.join(3)
            self.assertFalse(reader.is_alive(), "EOF must not wait for helper release")
        self.assertEqual(out, [payload])
        self.assertEqual(err, [b"\x00\xfferr"])
        self.assertIsNone(process.poll(), "helper must retain result for PG retry")
        result = self.until_confirmed(run)
        self.assertEqual(result["root_exit_code"], 0)
        self.assertEqual(result["proof"], "waitpid-ECHILD")
        saved = (run["state"] / "result.json").read_text()
        self.assertNotIn(run["token"], saved)
        self.assertNotIn("arguments", saved)

    def test_double_fork_setsid_term_ignoring_descendant(self):
        run = self.start("import os,signal,time; p=os.fork(); "
                         "exec('if p == 0:\\n os.setsid()\\n if os.fork(): os._exit(0)\\n signal.signal(signal.SIGTERM,signal.SIG_IGN)\\n while True: time.sleep(.01)\\n'); os._exit(7)")
        self.bootstrap(run)
        time.sleep(.15)
        self.assertFalse(self.request(run, "status")["no_children"])
        result = self.request(run, "stop", timeout=2000)
        self.assertEqual((result["state"], result["no_children"], result["root_exit_code"]), ("CONFIRMED", True, 7))
        self.assertGreaterEqual(result["reaped_count"], 3)
        self.assertEqual(result["method"], "FORCE_KILL")

    def test_invalid_auth_binding_and_replay_cannot_stop_run(self):
        run = self.start("import time; time.sleep(30)")
        self.bootstrap(run)
        for change in (lambda e: e.update(mac="0" * 64),
                       lambda e: e["payload"]["binding"].update(epoch=2)):
            # copy binding, so tampering cannot modify the test's authentic binding.
            binding = dict(run["binding"])
            with self.assertRaises(ValueError):
                self.request(run, "stop", timeout=500, mutation=change)
            run["binding"] = binding
        self.assertEqual(self.request(run, "status")["state"], "RUNNING")
        run["sequence"] -= 1
        with self.assertRaises(ValueError):
            self.request(run, "stop", timeout=500)
        self.assertEqual(self.request(run, "status")["state"], "RUNNING")

    def test_stop_one_run_leaves_other_running(self):
        first = self.start("import time; time.sleep(30)")
        second = self.start("import time; time.sleep(30)")
        self.bootstrap(first)
        self.bootstrap(second)
        self.assertTrue(self.request(first, "stop", timeout=1500)["no_children"])
        self.assertEqual(self.request(second, "status")["state"], "RUNNING")

    def test_workload_overrides_and_unicode_hash_do_not_change_helper_imports(self):
        run = self.start("import os,sys; os.write(1,(os.environ['TASK18_SECRET']+sys.argv[1]).encode())",
                         {"TASK18_SECRET": "secret-未", "PYTHONPATH": "/no/such/helper/imports"}, ["知"])
        self.bootstrap(run)
        self.assertEqual(run["process"].stdout.read(), "secret-未知".encode())
        self.until_confirmed(run)
        for path in run["state"].iterdir():
            data = path.read_bytes()
            self.assertNotIn(b"TASK18_SECRET", data)
            self.assertNotIn(b"secret-", data)
            self.assertNotIn(run["token"].encode(), data)

    def test_changed_command_hash_rejects_before_child_submission(self):
        run = self.start("open('hash-mismatch', 'w').write('bad')")
        run["launch"]["environment"]["CHANGED"] = "true"
        with self.assertRaises(ValueError):
            self.bootstrap(run)
        self.assertFalse((run["state"] / "result.json").exists())
        self.assertFalse((self.root / "hash-mismatch").exists())
        self.assertTrue(self.request(run, "stop", timeout=1000)["no_children"])

    def test_malformed_and_oversized_control_do_not_stop_workload(self):
        run = self.start("import time; time.sleep(30)")
        self.bootstrap(run)
        for raw in (b'{"payload":{},"payload":{}}\n', b"x" * 1048577 + b"\n"):
            with socket.socket(socket.AF_UNIX) as channel:
                channel.settimeout(3)
                channel.connect(str(run["socket"]))
                try:
                    channel.sendall(raw)
                    self.assertEqual(channel.recv(1), b"")
                except (BrokenPipeError, ConnectionResetError):
                    pass
            self.assertEqual(self.request(run, "status")["state"], "RUNNING")

    def test_root_exit_does_not_hide_adopted_descendant(self):
        run = self.start("import os,time; p=os.fork(); exec('if p == 0:\\n while True: time.sleep(.01)\\n'); os._exit(13)")
        self.bootstrap(run)
        time.sleep(.1)
        result = self.request(run, "status")
        self.assertEqual(result["root_exit_code"], 13)
        self.assertFalse(result["no_children"])
        self.assertEqual(result["state"], "RUNNING")
        self.assertTrue(self.request(run, "stop", timeout=1000)["no_children"])

    def test_partial_frame_timeout_does_not_terminate_helper(self):
        run = self.start("import time; time.sleep(30)")
        self.bootstrap(run)
        with socket.socket(socket.AF_UNIX) as channel:
            channel.settimeout(3)
            channel.connect(str(run["socket"]))
            channel.sendall(b'{"payload":')
            self.assertEqual(channel.recv(1), b"")
        self.assertEqual(self.request(run, "status")["state"], "RUNNING")

    def test_published_gate_identity_bounds_survive_helper_transport(self):
        run = self.start(binding_overrides={"installation_id": "i" * 512, "storage_id": "s" * 512})
        self.bootstrap(run)
        self.assertTrue(self.until_confirmed(run)["no_children"])

    def test_authenticated_wrong_binding_cannot_control_workload(self):
        run = self.start("import time; time.sleep(30)")
        self.bootstrap(run)
        def tamper(envelope):
            envelope["payload"]["binding"] = dict(envelope["payload"]["binding"], epoch=2)
            envelope["mac"] = hmac.new(bytes.fromhex(run["token"]), DOMAIN + canonical(envelope["payload"]), hashlib.sha256).hexdigest()
        with self.assertRaises(ValueError):
            self.request(run, "stop", timeout=1000, mutation=tamper)
        self.assertEqual(self.request(run, "status")["state"], "RUNNING")

    def test_boolean_epoch_cannot_alias_authenticated_integer_binding(self):
        run = self.start("import time; time.sleep(30)")
        self.bootstrap(run)
        def tamper(envelope):
            envelope["payload"]["binding"] = dict(envelope["payload"]["binding"], epoch=True)
            envelope["mac"] = hmac.new(bytes.fromhex(run["token"]), DOMAIN + canonical(envelope["payload"]), hashlib.sha256).hexdigest()
        with self.assertRaises(ValueError):
            self.request(run, "stop", timeout=1000, mutation=tamper)
        self.assertEqual(self.request(run, "status")["state"], "RUNNING")

    def test_fork_during_term_is_adopted_and_killed_before_confirmation(self):
        run = self.start("import os,signal,time; "
                         "exec('def terminate(*args):\\n p=os.fork()\\n if p: os._exit(0)\\n signal.signal(signal.SIGTERM,signal.SIG_IGN)\\n while True: time.sleep(.01)\\n'); "
                         "signal.signal(signal.SIGTERM,terminate); os.write(1,b'ready'); time.sleep(30)")
        self.bootstrap(run)
        self.assertEqual(run["process"].stdout.read(5), b"ready")
        result = self.request(run, "stop", timeout=2000)
        self.assertEqual(result["state"], "CONFIRMED")
        self.assertEqual(result["root_exit_code"], 0)
        self.assertGreaterEqual(result["reaped_count"], 2)
        self.assertEqual(result["method"], "FORCE_KILL")

    def test_lost_bootstrap_ack_cannot_spawn_again_and_stop_still_authenticates(self):
        run = self.start("import time; open('once', 'a').write('once\\n'); time.sleep(30)")
        payload = {"protocol": 2, "binding": run["binding"], "sequence": 0, "nonce": os.urandom(32).hex(),
                   "action": "bootstrap", "timeout_ms": 0, "launch": run["launch"]}
        envelope = {"payload": payload, "token": run["token"],
                    "mac": hmac.new(bytes.fromhex(run["token"]), DOMAIN + canonical(payload), hashlib.sha256).hexdigest()}
        with socket.socket(socket.AF_UNIX) as channel:
            channel.connect(str(run["socket"]))
            channel.sendall(canonical(envelope) + b"\n")
            # Deliberately discard acknowledgement; caller must never retry Popen/bootstrap.
        run["sequence"] = 1
        deadline = time.monotonic() + 2
        while not (self.root / "once").exists() and time.monotonic() < deadline:
            time.sleep(.01)
        self.assertTrue((self.root / "once").exists())
        with self.assertRaises(ValueError):
            self.bootstrap(run)
        self.assertTrue(self.request(run, "stop", timeout=1000)["no_children"])
        self.assertEqual((self.root / "once").read_text(), "once\n")

    def test_deep_malformed_json_does_not_kill_running_helper(self):
        run = self.start("import time; time.sleep(30)")
        self.bootstrap(run)
        with socket.socket(socket.AF_UNIX) as channel:
            channel.settimeout(2)
            channel.connect(str(run["socket"]))
            channel.sendall(b"[" * 2000 + b"]" * 2000 + b"\n")
            self.assertEqual(channel.recv(1), b"")
        time.sleep(.05)
        self.assertIsNone(run["process"].poll(), "malformed control must never terminate live helper")
        self.assertEqual(self.request(run, "status")["state"], "RUNNING")

    def test_killed_helper_cannot_prove_live_child_absent(self):
        run = self.start("import time; time.sleep(30)")
        root_pid = self.bootstrap(run)["root_pid"]
        run["process"].kill()
        run["process"].wait(timeout=3)
        self.assertTrue(Path("/proc/" + str(root_pid)).exists())
        with self.assertRaises((OSError, ValueError)):
            self.request(run, "stop", timeout=100)
        os.kill(root_pid, signal.SIGKILL)


if __name__ == "__main__":
    unittest.main()
