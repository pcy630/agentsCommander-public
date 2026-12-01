"""Fixed container layout shared by the PID1 entrypoint, the install stage and the migration stage.

Every path below is baked into the image by ops/docker/Dockerfile and written verbatim into
/etc/agentsmaster/install.properties, so the entrypoint, the installer and
`dev.agentsmaster.web.ContainerInstallation` can never disagree about where the marker, the live
identity, the trust material or the R2 helper script live. Nothing here is configurable at runtime:
a deployment that needs another root mounts another volume, it does not move the layout.

The release contract shipped beside this module supplies the default schema for both app and migration.
"""

import json
from pathlib import Path

# Application payload.
APP_HOME = "/opt/agentsmaster"
APP_JAR = APP_HOME + "/app/app.jar"
BIN_DIR = APP_HOME + "/bin"
RUNTIME_DIR = APP_HOME + "/runtime"
WEB_ROOT = APP_HOME + "/web"
LICENSE_DIR = APP_HOME + "/licenses"
HELPER_SCRIPT = RUNTIME_DIR + "/run_helper.py"
JAVA_FALLBACK = "/opt/java/openjdk/bin/java"

# Private configuration. Empty in the image: /etc/agentsmaster is a runtime mount.
CONFIG_DIR = "/etc/agentsmaster"
WEB_PROPERTIES = CONFIG_DIR + "/web.properties"
INSTALL_PROPERTIES = CONFIG_DIR + "/install.properties"
INSTALL_MARKER = CONFIG_DIR + "/install.marker"
DB_PROPERTIES = CONFIG_DIR + "/db.properties"
AUTH_KEY = CONFIG_DIR + "/auth.key"
# Written by the host (R4) and mounted read-only: the installer only prepares the paths.
TRUST_PUBLIC_KEY = CONFIG_DIR + "/trust-public.pem"
EVIDENCE_ROOT = CONFIG_DIR + "/evidence"

# Persistent volume root.
DATA_ROOT = "/var/lib/agentsmaster"
PROJECTS_DIR = DATA_ROOT + "/projects"
ATTACHMENTS_DIR = DATA_ROOT + "/attachments"
LOGS_DIR = DATA_ROOT + "/logs"
CLI_HOME = DATA_ROOT + "/cli-home"
# Native state directories the pinned CLIs keep under $HOME. They sit inside CLI_HOME, which is inside
# the one writable data volume, so a rebuilt container inherits the operator's CLI login and the DSH
# sessions without a second mount. `~/.dsh` and `~/.agents` are DSH's own documented defaults (DSH_HOME
# and DSH_AGENTS_HOME); the image sets both explicitly so the location cannot drift with HOME.
# They are deliberately NOT in DATA_DIRS: like `.codex`/`.codebuddy` they are created by the CLI on
# first use, and the fixed seven-directory contract the installer records stays exactly as it was.
DSH_HOME = CLI_HOME + "/.dsh"
DSH_AGENTS_HOME = CLI_HOME + "/.agents"
HELPER_STATE_ROOT = DATA_ROOT + "/helper-state"
HELPER_SOCKET_ROOT = DATA_ROOT + "/helper-sockets"
LIVE_DIR = DATA_ROOT + "/live"
LIVE_IDENTITY = LIVE_DIR + "/live.json"
DATA_DIRS = (PROJECTS_DIR, ATTACHMENTS_DIR, LOGS_DIR, CLI_HOME, HELPER_STATE_ROOT,
             HELPER_SOCKET_ROOT, LIVE_DIR)

# The helper runs as `python3 -I <script>`, so the interpreter is the executable and the script is a
# trusted absolute file (ContainerProcessSupervisor.validateConfiguration).
HELPER_EXECUTABLE = "/usr/bin/python3"

# Non-root runtime identity. Every persistent directory is owned by this uid/gid.
APP_UID = 10001
APP_GID = 10001

# Installed entrypoints (the image renames the Python modules to operator-facing commands).
ENTRYPOINT = BIN_DIR + "/entrypoint.py"
INSTALL_INIT = BIN_DIR + "/install-init.py"
MIGRATE = BIN_DIR + "/migrate.py"


def release_schema_version():
    here = Path(__file__).resolve()
    contract = here.with_name("release-contract.json")
    if not contract.is_file():
        # Developers can run these same entrypoints directly from the source checkout.
        contract = here.parents[3] / "contracts/release-contract.json"
    try:
        version = json.loads(contract.read_bytes())["expectedSchemaVersion"]
    except (OSError, KeyError, TypeError, ValueError) as failure:
        raise ValueError("RELEASE_CONTRACT_UNAVAILABLE_OR_INVALID") from failure
    if type(version) is not int or not 1 <= version <= 9999:
        raise ValueError("RELEASE_CONTRACT_SCHEMA_VERSION_INVALID")
    return str(version)


def container_path(root, absolute):
    """`root` joined with a container-absolute path, for tests and host-side runs.

    The configured value stays the container path; only the physical location moves, so a test can
    exercise the real absolute layout inside a temporary directory.
    """
    from pathlib import Path, PurePosixPath

    root = Path(root)
    parts = PurePosixPath(absolute).parts
    if not parts or parts[0] != "/":
        raise ValueError("container path must be absolute: " + str(absolute))
    return root.joinpath(*parts[1:])
