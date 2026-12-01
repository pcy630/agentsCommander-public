#!/usr/bin/env python3
"""Container PID1 entrypoint.

python3 starts as PID 1 and immediately `execv`s the JVM, so the application itself is PID 1
(`ContainerInstallation.capture` refuses anything else) and a JVM exit is a container exit -- there
is no restart loop here, by design.

Two modes, and the difference is a safety property rather than a convenience:

* A one-shot operator command (`--container-control`, `--container-install-init`, `--migrate`,
  `--bootstrap-admin`, `--issue-setup-code`, `--recover-admin`) is passed straight to the jar. These
  commands never own the live identity: `--container-control status|challenge|accept` attaches to the
  identity PID 1 wrote, and `--container-install-init` must not create one at all. Deleting the live
  file for them would turn "the running deployment" into "an unregistered one".
* An ordinary start first removes the previous live identity file. `capture()` creates it with
  CREATE_NEW and never replaces an existing identity, so a second start on the same volume would
  otherwise refuse to boot. The directory itself is kept (it must stay 0700 and owned by the JVM
  user) and only the file is unlinked, before the JVM can observe the old incarnation.
  The removal is unconditional, which is only sound while exactly one container owns a volume: a
  second container pointed at the same volume would unlink the *running* incarnation's file before
  its own deployment lock refuses to start (R6 must never share the volume, and the lock is what
  makes the "one deployment, one volume" rule enforceable by the application).

Environment variables are the only input besides argv. A missing or malformed value prints one
reason line to stderr and exits 2 without starting the JVM: a container that boots with a guessed
path is worse than one that refuses.
"""
import os
import posixpath
import re
import shutil
import sys
from pathlib import Path

import layout

# One-shot commands dispatched by AgentWorkbenchApplication.dispatchMaintenance before any Spring.
ONESHOT = (
    "--container-control",
    "--workflow-format-control",
    "--container-install-init",
    "--migrate",
    "--bootstrap-admin",
    "--issue-setup-code",
    "--recover-admin",
)

DEFAULT_BIND_ADDRESS = "127.0.0.1"
DEFAULT_WEB_PORT = "8080"
DEFAULT_CONTAINER_NETWORK = "true"
PORT = re.compile(r"[1-9][0-9]{0,4}")
SCHEMA_VERSION = re.compile(r"[1-9][0-9]{0,3}")
BIND_ADDRESS = re.compile(r"[0-9A-Za-z_.:\[\]-]{1,253}")
# The only bind addresses `agentsmaster.auth.container-network` admits (ConsoleNetworkPolicy).
WILDCARD_BIND_ADDRESS = ("0.0.0.0", "::", "[::]")

JVM_FLAGS = ("-XX:+ExitOnOutOfMemoryError",)


class ConfigError(Exception):
    """A refused environment. The message is a single line naming the variable and the reason."""


def is_oneshot(args):
    """True when argv starts with a one-shot maintenance command."""
    return bool(args) and args[0] in ONESHOT


def java_executable(env):
    """The JVM to exec: an explicit override, then PATH, then the Temurin image location."""
    override = (env.get("AGENTSMASTER_JAVA") or "").strip()
    if override:
        return override
    found = shutil.which("java")
    return found or layout.JAVA_FALLBACK


def absolute_path(env, name, default):
    """A required absolute container path from `name`, or `default` when unset.

    The default is already a normalised container path and is returned untouched: normalising a POSIX
    path on Windows would turn it into a relative one.
    """
    raw = (env.get(name) or "").strip()
    if not raw:
        return default
    value = os.path.normpath(raw)
    if not os.path.isabs(value):
        raise ConfigError(name + " must be an absolute path, not " + repr(raw))
    return value


def child_path(base, name):
    """`base` joined with a single child, keeping a container-absolute base intact off Linux."""
    return posixpath.join(base, name) if base.startswith("/") else os.path.join(base, name)


def bounded(env, name, default, pattern, low, high):
    """A decimal setting from `name` inside [low, high]."""
    raw = (env.get(name) or "").strip() or default
    if not pattern.fullmatch(raw):
        raise ConfigError(name + " must be a decimal number, not " + repr(raw))
    value = int(raw)
    if not low <= value <= high:
        raise ConfigError(name + " must be between %d and %d, not %d" % (low, high, value))
    return value


def live_identity_path(env):
    """Where PID1 records this incarnation, the same value install.properties must name."""
    return Path(absolute_path(env, "AGENTSMASTER_LIVE_IDENTITY", layout.LIVE_IDENTITY))


def container_network(env):
    """`agentsmaster.auth.container-network` for a wildcard bind, from the environment.

    `ConsoleNetworkPolicy` refuses `0.0.0.0` in local mode unless this key is true, and only in local
    mode: a remote deployment is bound to its HTTPS origin instead. The gateway is the only published
    port, so the container wildcard bind is the normal deployment shape and the default here is true;
    an explicit false makes such a deployment refuse to start instead of silently listening wider than
    the operator expected. The value is parsed even when the bind is not wildcard, so a malformed
    setting is a refusal rather than dead configuration.
    """
    raw = (env.get("AGENTSMASTER_AUTH_CONTAINER_NETWORK") or "").strip().lower()
    value = raw or DEFAULT_CONTAINER_NETWORK
    if value not in ("true", "false"):
        raise ConfigError("AGENTSMASTER_AUTH_CONTAINER_NETWORK must be true or false, not " + repr(raw))
    return value


def server_arguments(env):
    """The arguments of an ordinary start, in a stable order.

    `agentsmaster.process.supervisor=container` selects the R2 subreaper supervisor, and the install
    config is the fixed 13-key file the installer wrote. The four directory flags and the expected
    schema version are passed on the command line rather than read from web.properties so a stale
    mounted configuration cannot point a container at another deployment's data.

    `--agentsmaster.auth.key-file` is passed for the same reason: the console key is part of the fixed
    layout (`layout.AUTH_KEY`), the application requires the property without a default, and deriving
    it here means a deployment cannot mount the volume at one path and configure another. It is a
    path, never the key: the file itself stays 32 raw bytes at 0600 created by the init stage.

    `--agentsmaster.auth.container-network` is added only for a container wildcard bind: it is the one
    setting the policy consults, so emitting it anywhere else would suggest a permission that does not
    exist. The port and address stay last so a deployment that reads this argv sees the bind first.
    """
    deployment = absolute_path(env, "AGENTSMASTER_DEPLOYMENT_DIR", layout.DATA_ROOT)
    projects = absolute_path(env, "AGENTSMASTER_PROJECTS_DIR",
                             child_path(deployment, "projects"))
    attachments = absolute_path(env, "AGENTSMASTER_ATTACHMENTS_DIR",
                                child_path(deployment, "attachments"))
    logs = absolute_path(env, "AGENTSMASTER_LOG_DIR", child_path(deployment, "logs"))
    try:
        schema_default = (env.get("AGENTSMASTER_RELEASE_EXPECTED_SCHEMA_VERSION") or "").strip() or layout.release_schema_version()
    except ValueError as failure:
        raise ConfigError(str(failure)) from failure
    schema_version = bounded(env, "AGENTSMASTER_RELEASE_EXPECTED_SCHEMA_VERSION",
                             schema_default, SCHEMA_VERSION, 1, 9999)
    port = bounded(env, "AGENTSMASTER_WEB_PORT", DEFAULT_WEB_PORT, PORT, 1, 65535)
    address = (env.get("AGENTSMASTER_BIND_ADDRESS") or "").strip() or DEFAULT_BIND_ADDRESS
    if not BIND_ADDRESS.fullmatch(address):
        raise ConfigError("AGENTSMASTER_BIND_ADDRESS is not an address, got " + repr(address))
    network = container_network(env)
    arguments = [
        "--spring.config.additional-location=optional:file:" + layout.WEB_PROPERTIES,
        "--agentsmaster.process.supervisor=container",
        "--agentsmaster.container.install-config=" + layout.INSTALL_PROPERTIES,
        "--agentsmaster.auth.key-file=" + layout.AUTH_KEY,
        "--agentsmaster.deployment.dir=" + deployment,
        "--agentsmaster.projects.dir=" + projects,
        "--agentsmaster.attachments.dir=" + attachments,
        "--agentsmaster.log.dir=" + logs,
        "--agentsmaster.release.expected-schema-version=%d" % schema_version,
        "--server.port=%d" % port,
        "--server.address=" + address,
    ]
    if address in WILDCARD_BIND_ADDRESS:
        arguments.append("--agentsmaster.auth.container-network=" + network)
    format_file = (env.get("AGENTSMASTER_FORMAT_FILE") or "").strip()
    if not format_file and os.path.lexists("/etc/agentsmaster/format-mount.properties"):
        raise ConfigError("registered format ledger requires AGENTSMASTER_FORMAT_FILE")
    if format_file:
        if re.fullmatch(r"[a-z0-9][a-z0-9_-]{0,63}\.properties", format_file) is None:
            raise ConfigError("invalid installed format configuration name")
        arguments.append("--agentsmaster.workflow.format-maintenance.config=/run/agentsmaster-format/" + format_file)
    return arguments


def build_argv(args, env, java=None):
    """The complete java argv for `args`.

    One-shot commands are passed through untouched, so an operator command and a container start can
    never be confused for one another by this script. Anything else gets the ordinary start
    arguments, with extra argv appended last so an explicit override still wins in Spring.
    """
    executable = java or java_executable(env)
    base = [executable, *JVM_FLAGS, "-jar", layout.APP_JAR]
    if is_oneshot(args):
        return base + list(args)
    return base + server_arguments(env) + list(args)


def reset_live_identity(env):
    """Remove the previous live identity file; True when one existed.

    The parent directory is created at 0700 when absent, because `capture()` requires an existing
    private directory owned by PID 1 and a fresh volume may not have one yet.
    """
    path = live_identity_path(env)
    parent = path.parent
    if not parent.is_dir():
        parent.mkdir(parents=True, mode=0o700, exist_ok=True)
        if os.name == "posix":
            os.chmod(parent, 0o700)
    try:
        path.unlink()
    except FileNotFoundError:
        return False
    return True


def main(argv=None, env=None, execv=None, err=None):
    """Validate, reset the identity when appropriate, then replace this process with the JVM."""
    args = list(sys.argv[1:] if argv is None else argv)
    environment = dict(os.environ if env is None else env)
    failure_stream = sys.stderr if err is None else err
    replace = os.execv if execv is None else execv
    try:
        arguments = build_argv(args, environment)
        if not is_oneshot(args):
            reset_live_identity(environment)
    except ConfigError as refusal:
        print("entrypoint refused: " + str(refusal), file=failure_stream)
        return 2
    except OSError as refusal:
        print("entrypoint refused: unable to reset the live identity (%s)" % refusal,
              file=failure_stream)
        return 2
    replace(arguments[0], arguments)
    return 0


if __name__ == "__main__":
    sys.exit(main())
