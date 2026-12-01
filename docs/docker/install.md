# Install agentsCommander with Docker

This is the only supported installation path for the container distribution. It assumes one host,
one operator, Linux/amd64, and a single Docker daemon on that host.

## What you need

| Requirement | Why |
| --- | --- |
| Linux/amd64 | The image ships a linux-amd64 native CLI binary. No other platform is tested. |
| Docker 24 or newer with the Compose plugin, v2 or newer | Use the plugin (`docker compose`), not the legacy `docker-compose` v1 script. `docker compose version` prints `Docker Compose version vX.Y.Z`: X must be 2 or greater, and a newer major (v5, for example) is fine — the plugin's major version moves independently of Docker's, so an up-to-date host does not need a downgrade. The v1 script, and the `docker compose` subcommand of a v1 CLI, are not supported. |
| 2 vCPU, 4 GB RAM; plan at least 20 GB of free disk as an installation capacity budget | Budget space for downloading or loading the images, then additional space for growing `./data`, `./db` and backups. The required space depends on workload and retained backups. |
| `python3` and `openssl` **on the host** | The maintenance tools sign with Ed25519 through OpenSSL. |
| A Docker daemon you control and permission to run Docker commands | The host tool stops and inspects containers by name. |
| `postgres:18.6`, available from Docker Hub or loaded locally | Compose runs three services from three images: this one, the application image and the gateway image you built or loaded. An air-gapped host needs all three loaded under the references in `.env`: Compose may try to build the gateway when its image is missing locally, and that build pulls the `nginx:1.29-alpine` base image. |

You do not need Java, Maven, Node or pnpm: the application image is built before it reaches you.

## 0. Get the install package

The package is a **directory** produced by the release tooling (`python3 ops/docker/package_installer.py
build`); it is not a source checkout. It contains `compose.yaml`, `.env.example`, `docker/` (the
image definition and its lock file), `gateway/`, `tools/`, `docs/`, `licenses/`, `release.json`,
`README-INSTALL.md` and `SHA256SUMS`.

Check the external digest for the object you received:

- **Tarball:** obtain the archive's SHA-256 separately and compare it before extracting:

  ```bash
  sha256sum /path/to/agentscommander-0.1.0-install.tar.gz
  ```

  Extract it with `--strip-components=1` so the files land side by side in the install directory.
- **Directory:** obtain the published SHA-256 of its `SHA256SUMS` file separately, then compare:

  ```bash
  sha256sum /path/to/the/package-directory/SHA256SUMS
  ```

The archive digest and the digest of `SHA256SUMS` cover different files and are not interchangeable.
For either delivery form, step 1 checks the extracted contents with `sha256sum --check --strict
SHA256SUMS`.

## 1. Create the install directory

```bash
sudo install -d -m 0700 -o "$(id -u)" -g "$(id -g)" /srv/agentscommander
cd /srv/agentscommander
```

Unpack the install package here, so you have `compose.yaml`, `.env.example`, `docker/`, `gateway/`,
`tools/`, `docs/`, `licenses/`, `release.json`, `README-INSTALL.md` and `SHA256SUMS` side by side.
Check the package before using it, from inside the directory you unpacked it into:

```bash
sha256sum --check --strict SHA256SUMS
```

`release.json` records what the package was built from: `version`, `image`, the entry digest and the
source commit when the tool could read one. It is a record, not a proof — `SHA256SUMS` and this file
are produced together, so they can only show internal consistency. Its `entries.count` counts the
files copied out of the repository, so `SHA256SUMS` lists a few more lines than that: the packager
also hashes `release.json` and `README-INSTALL.md`, and lists every file except `SHA256SUMS` itself.

Keep a separate, unmodified copy of the matching extracted package for a later restore. The installed
directory can also be the package source if it remains available; do not remove it before the restore
instructions have copied the package files to the new directory.

These examples use Compose project `agentsmaster`, app container `agentsmaster-app-1`, port `8080`
and the `/srv/agentscommander` paths. For an isolated installation, choose a unique project and
unused port and consistently substitute its installation, host-ledger, backup and restore paths.
Set `PROJECT` to the chosen project and pass `-p "$PROJECT"` on every `docker compose` command,
including commands run with `sudo`; use that same project for `--old-project` and all restore Compose
commands. After starting, obtain the actual app container name with
`docker inspect --format '{{.Name}}' "$(docker compose -p "$PROJECT" ps -q app)"` (remove the leading
`/`) and use that name in every host-tool `--container` argument. Do not reuse another installation's
project or directories.

## 2. Fill in `.env`

```bash
cp .env.example .env
chmod 0600 .env
```

Set at least:

| Key | Meaning |
| --- | --- |
| `AGENTSMASTER_IMAGE` | `agentscommander:<version>` — the image you built or loaded. `release.json` names the reference the packager was told to use; if that tag is not on the host, the tag you actually loaded is the one to write here (`docker images | grep agentscommander`). |
| `AGENTSMASTER_GATEWAY_IMAGE` | `agentscommander-gateway:<version>` — the matching gateway image you built or loaded, by the same rule. |
| `POSTGRES_PASSWORD` | The application and migration role password. Generate it with `openssl rand -hex 32`. It must match `[A-Za-z0-9_-]{16,128}`. The database initializer, `config/db.properties` and the console use this value for the same role. |
| `AGENTSMASTER_HOST_PORT` | The host port the gateway publishes. Defaults to `8080`. |
| `AGENTSMASTER_BIND_ADDRESS` | Where the gateway listens. Defaults to `127.0.0.1` — keep it. |
| `AGENTSMASTER_AUTH_MODE` | `local` for loopback HTTP, `remote` for HTTPS behind your own proxy. |
| `AGENTSMASTER_PUBLIC_ORIGIN` | The exact origin the browser uses, e.g. `http://127.0.0.1:8080` or `https://console.example.com`. Required for `remote`; in `local` mode it must also match the browser host and port when those differ from the default. |

For a non-default port, replace `8080` in the health and queue examples throughout these documents
and set the exact corresponding `AGENTSMASTER_PUBLIC_ORIGIN`. If using an SSH loopback tunnel,
forward the same port and open the matching browser origin; neither the tunnel nor a different port
automatically updates the configured origin.

`POSTGRES_PASSWORD` is written into the database container, into `config/db.properties` and into the
console's own datasource from this single value. Changing it in `.env` later does **not** change it in
the database; the installation then refuses to connect instead of falling back to anything.

On an empty data directory, PostgreSQL starts with a distinct `am_bootstrap` cluster administrator
and creates the configured runtime login without SUPERUSER, CREATEROLE or CREATEDB. The runtime
login owns this installation database and runs its existing migration commands. Set
`AGENTSMASTER_DB_BOOTSTRAP_PASSWORD` in `.env` if you need a retained administrator credential;
otherwise the initializer generates a separate password inside the database process. Recovery
administration uses the database container's local socket with the bootstrap identity. Existing
data directories keep their original roles and passwords. Any change to an existing installation's
roles requires a separate administrator-led maintenance operation. For a fresh format maintenance
installation, use `python3 tools/format_compose.py provision --help` to provision distinct runtime,
legacy reader, maintenance and installer roles. The bootstrap identity owns the dedicated database.
Give the one-shot `migrate` and `install-record` services the installer database descriptor using
`compose.role-installer.yaml` and `AGENTSMASTER_INSTALLER_DESCRIPTOR_DIR`. After both services succeed,
use `format_compose.py seal-roles` to close installer login before starting the app. Keep the
installer Compose overlay scoped to the one-shot services.

## 3. Mint the installation (once)

The install stage runs as uid/gid 10001 inside the image and cannot repair a directory it does not
own, so create the two mounts with that ownership first. Let Docker create `db/` — the PostgreSQL
entrypoint chowns its own data directory.

```bash
sudo install -d -m 0700 -o 10001 -g 10001 config data config/evidence
```

`config/evidence` has to exist before the stage runs and must belong to uid 10001: the host tool signs
into it and never creates it. A stage that cannot write there refuses before anything else is written.

```bash
docker compose --profile init run --rm init
```

This writes four files inside the `config/` directory created above:

| File | Owner | Purpose |
| --- | --- | --- |
| `install.properties` | uid 10001, mode 0600 | The fixed layout plus the five installation identities. |
| `install.marker` | uid 10001, mode 0600 | The same five identities, checked on every start. |
| `db.properties` | uid 10001, mode 0600 | `url`, `username`, `password`, `schema`. |
| `auth.key` | uid 10001, mode 0600 | 32 bytes. Without it no stored password, TOTP secret or recovery code can ever be decrypted again. **Back it up.** |

Later steps add two public-key artifacts with different modes, and that is expected: `install-trust`
writes `config/trust-public.pem` at 0644 and widens `config/evidence` to 0755.

The command is idempotent: run it twice and the second run reports `INSTALL_INIT_OK state=EXISTING`.
It refuses, without rewriting anything, if the existing files describe a different installation.

Do not run it a second time to "fix" a problem. If it refuses, read the reason.

If you need to inspect what the stage produced, do it as root — the directories are 0700 and belong to
uid 10001, so `stat`, `ls` and `cat` as an ordinary user report "No such file or directory" for files
that exist. The glob has to be expanded by root's own shell for the same reason:

```bash
sudo sh -c "stat -c '%a %u:%g %n' config config/* data"
```

## 4. Migrate the empty database (once)

```bash
docker compose --profile migrate run --rm migrate
```

Read the target version from `expectedSchemaVersion` in the installed `tools/install/release-contract.json`.
On a fresh database, the command exits with code 0 and the final `MIGRATION_MIGRATE_OK` line reports `from=0` and the target version in `to`.
When you run it again, it validates the existing migration checksums and reports the target version in both `from` and `to`.
If the configured target disagrees with the migrations inside the image, the migration command refuses
before Flyway writes schema history or business objects. The console checks the schema at startup, so an
unmigrated database makes it refuse to start rather than serve a partial schema.

## 5. Create the deployment record (once)

```bash
docker compose --profile install-record run --rm install-record
```

Expect exit code 0 and the row described below; a non-zero exit means nothing was recorded. This
writes the single `container_deployment` row every later gate call reads, with `trust_state=UNBOUND`
and `registration_state=UNREGISTERED`. It runs after the schema is at the version the image expects
(the gate refuses otherwise) and it refuses to rewrite an existing record — a second run is a no-op,
not a reset.

Skipping this step does not fail at `up -d`: the application container starts, refuses the missing row
with `missing explicit installation state`, and exits. `restart: "no"` does not bring it back, the
gateway answers `502` at your public origin, and the interactive `docker exec` that issues a setup
code has no running container to attach to. Run this stage, then start the app again.

## 6. Start the stack

```bash
docker compose up -d
docker compose ps
```

`up -d` uses the image references in `.env`. The gateway service also carries a build definition, so
when `AGENTSMASTER_GATEWAY_IMAGE` is absent locally Compose may try to build it instead, and that
build pulls the `nginx:1.29-alpine` base image. Load the released gateway image first and no build
happens.

Only the gateway publishes a port. The application and the database are reachable inside the compose
network and nowhere else.

```bash
curl -fsS http://127.0.0.1:8080/internal/health/live      # {"status":"live"}
curl -fsS http://127.0.0.1:8080/internal/health/ready     # {"status":"ready",...}
```

`live` is the process. `ready` also checks the database, the schema version and the writable
volumes. A `503` from `ready` names a machine-readable reason (`database_unavailable`,
`schema_version_mismatch`, `storage_read_only`, …) and never a host, a user or a secret.

## 7. Create the administrator

The stack from step 6 has to be running, and the host tool below records the issuance in the host
ledger, so step 8's `keygen` has to have run before this step; `install-trust` in the same visit
publishes the public key the application reads for evidence. Run both, return here to create the
administrator, then finish step 8's `register` before proceeding to step 9.

The bundled docs and `docker compose exec` cannot issue a code without a terminal. Use the host tool,
which records the issuance in the ledger and then prints the exact one-shot command to run in an
interactive terminal:

```bash
export TOOLS=/srv/agentscommander/tools/host
export CONFIG=/srv/agentscommander/config
export EVIDENCE=$CONFIG/evidence
export APP=agentsmaster-app-1        # the name step 1 showed you

sudo python3 $TOOLS/host_maintenance.py --root /srv/agentscommander-host issue-setup-code \
  --container "$APP"
```

It answers `"state":"ATTACH"` with the command to run — the one it prints uses `docker exec -it` and
the container name, which needs no project flag and is what you should use. Run it in a real
terminal: `-it` is not optional, and without a TTY on stdin it is refused instead of printing a code.
The equivalent compose form is `docker compose -p "$PROJECT" exec -it app java -jar
/opt/agentsmaster/app/app.jar --issue-setup-code --key-file /etc/agentsmaster/auth.key
--db-config /etc/agentsmaster/db.properties`; note that it does need `-p` like every other compose
command here.

The clear code is printed once, is not stored, and expires after 15 minutes. The host tool answers
`"state":"ALREADY_ISSUED"` on a second attempt: that reports its own ledger entry — it does not
stop the application from issuing another code.

If the code is lost or expired **before an administrator exists**, rerun the interactive
`docker exec -it ... --issue-setup-code ...` command above (or the equivalent Compose command). It
issues a fresh code and invalidates earlier codes and unfinished setup sessions. The command refuses
once an administrator exists; use login or administrator recovery in that case. Recovery cannot
create the first administrator.

Open the console at `AGENTSMASTER_PUBLIC_ORIGIN`, enter the current code in the first-run wizard,
and complete the password and TOTP setup. Store the one-time recovery codes privately; they are
shown once. Login and task execution are blocked until the administrator exists.

## 8. Register the installation with its host

An installation can be set up and logged into while it is unregistered, but it will not admit a
single task until the host registers the running container. This is the step that cannot be done from
inside the container, because it needs the signing key and the daemon.

On the host, outside any container, run the host tools with `sudo`: the 0700 configuration and data
directories belong to uid 10001, so the ordinary operator cannot read or write them. The examples
use the default Compose project name `agentsmaster`; if you override it, substitute the actual app
container name:

```bash
sudo install -d -m 0700 /srv/agentscommander-host
export TOOLS=/srv/agentscommander/tools/host
export CONFIG=/srv/agentscommander/config
export EVIDENCE=$CONFIG/evidence

sudo python3 $TOOLS/host_maintenance.py --root /srv/agentscommander-host keygen \
  --install-config $CONFIG/install.properties --evidence $EVIDENCE

sudo python3 $TOOLS/host_maintenance.py --root /srv/agentscommander-host install-trust \
  --install-config $CONFIG/install.properties

sudo python3 $TOOLS/host_maintenance.py --root /srv/agentscommander-host register \
  --container agentsmaster-app-1 --evidence $EVIDENCE
```

`keygen` creates the ledger and the Ed25519 key pair under `/srv/agentscommander-host`. No container
mounts that directory; only the public half is copied into `config/`. `register` performs the two
phases the gate requires (proposal, then the matching commit) and touches only the running
container.

Every host-tool command prints one JSON line on **stdout**. `"result":"OK"` is success; a refusal is
also one JSON line, with `"result":"REFUSED"` and a `"reason"`, and exits with status 2. Treat stderr
as diagnostics, not as the answer.

Check where you stand at any time:

```bash
sudo python3 $TOOLS/host_maintenance.py --root /srv/agentscommander-host status --container "$APP"
```

`status` reports `registration_state: "COMMITTED"` and `trust_state: "PINNED"` once registration
succeeded — `register` itself answers with a `state` field, while `status` names the same fact
`registration_state`. A restart of the container invalidates the registration: the gate compares the
container's PID 1 start time, so a stack that was restarted after registering does not hold a stop
target the ledger can certify. After such a restart, follow the controlled same-id fence path in
[operations.md](operations.md) instead of re-running `keygen`.

## 9. Start working

The queue starts **paused** and stays paused until you resume it explicitly. Resuming is a
cookie-authenticated console action: the console sends its own CSRF token and the exact origin, so a
hand-written `curl` without a session is answered `403` (or `401` when there is no session at all).
Resume it from the console, or reuse a live session's cookie:

```bash
# with a session cookie from the browser:
curl -sS -o /dev/null -w '%{http_code}\n' -X POST http://127.0.0.1:8080/api/queue/resume \
  -H "X-CSRF-Token: <token from the page>" -H "Origin: http://127.0.0.1:8080" \
  -H "Cookie: <session cookie>"
```

A `403` here is not a broken installation: it means the request was not made by the console's own
session. Do not use `curl -f`, which discards the response body that names the refusal.

Registration never resumes the queue by itself, and neither does recovery. That is deliberate: an
operator decides when work may be admitted again.

## Upgrading, backing up and restoring

See [operations.md](operations.md) and [backup-restore.md](backup-restore.md). Do not upgrade by
pulling a new image over a running stack.

## Supported scope

Verified: Linux/amd64, one host, one Docker daemon, local directories (no named volumes, no NFS), the
default runc runtime and a private PID namespace.

Not supported: automatic restart loops, multiple hosts or daemons, cloned volumes, rolling back a
schema by swapping the image, and any agent CLI login done for you. See
[troubleshooting.md](troubleshooting.md) for what each refusal means.
