# Back up, upgrade and restore

Three tools, one rule: none of them will leave you with a second half-alive installation. Where a
result would be ambiguous they refuse, name the reason, and exit 2.

All commands run on the host. They need `python3`, Docker and OpenSSL. Run the host tools with
`sudo`: the 0700 configuration and data directories are owned by uid 10001. These examples use
the default Compose project `agentsmaster` and its default database role and name.
For a custom installation, use the same project, actual app container name, port, origin and paths
throughout as described in [install.md](install.md), including each `-p` and `--old-project` below.

## Back up

The offline backup first freezes the gate and then stops and certifies the exact application
container. **Stopping the application interrupts active tasks.** Stop other clients and all other
host or container writers to the database and data directories before starting, and keep them stopped
until the command finishes. The guard cannot prevent direct writes outside this installation.
Only the default single-network Compose layout with the installation's config and data mounts is
accepted. External project mounts must be backed up separately; the guarded backup refuses extra
persistent mounts. This new stop-before-backup procedure still requires an end-to-end rehearsal.
Every registered project must have an existing canonical directory under `/var/lib/agentsmaster/`
outside the transient root-level `logs` and `helper-sockets` directories. Project-owned nested
directories named `logs` are included; projects outside the data volume require separate handling.

The example uses the installer's release-contract check. It exits before freezing the deployment
if the installed contract is missing or invalid.

```bash
INSTALL=/srv/agentscommander
SCHEMA_VERSION=$(sudo python3 -I -B - "$INSTALL/tools/install" <<'PY'
import sys
from pathlib import Path

install_tools = Path(sys.argv[1]).resolve()
if not (install_tools / "release-contract.json").is_file():
    sys.exit("Installed release contract is missing")
sys.path.insert(0, str(install_tools))
from layout import release_schema_version

try:
    print(release_schema_version())
except ValueError as failure:
    sys.exit(str(failure))
PY
) || exit $?
HOST="sudo python3 $INSTALL/tools/host/host_maintenance.py --root /srv/agentscommander-host"
EVIDENCE=$INSTALL/config/evidence
OPERATION=$(openssl rand -hex 32)
RELEASE_ID=0.1.0        # the release you installed; recorded in the bundle, not used to fetch anything
sudo install -d -m 0700 /srv/agentscommander-backup
$HOST maint-begin --container agentsmaster-app-1 --operation "$OPERATION"
$HOST stop-and-certify --mode stop --container agentsmaster-app-1 --operation "$OPERATION" --evidence "$EVIDENCE"
docker compose stop gateway

# Resolve the stable container name, not its transient id. The name is stored in the backup
# and restore finalize must reach a database container with that same name.
DB_CONTAINER=$(docker inspect --format '{{.Name}}' "$(docker compose ps -q db)")
DB_CONTAINER=${DB_CONTAINER#/}
sudo python3 "$INSTALL/tools/backup.py" create \
  --install-dir "$INSTALL" \
  --out /srv/agentscommander-backup \
  --release-id "$RELEASE_ID" \
  --schema-version "$SCHEMA_VERSION" \
  --frozen-operation "$OPERATION" \
  --host-root /srv/agentscommander-host \
  --pg-container "$DB_CONTAINER" --pg-user am_app --pg-database agentsmaster
```

Continue only if both maintenance commands succeed. Use the actual database user and database name
if they differ from the Compose defaults. Save the
`bundle` path returned by the command as `BACKUP`, and save `OPERATION`: both are needed later.
The tool requires the existing `config/db.properties`, `auth.key` and trusted public key.


The bundle contains:

| Artifact | Why it is in there |
| --- | --- |
| `db.dump` | The PostgreSQL state. `pg_dump -Fc` of the whole database. |
| `config.tar.gz` | `install.properties`, the marker, `db.properties`, and **`auth.key`** — without that key no stored password, TOTP secret or recovery code can ever be decrypted again. |
| `data.tar.gz` | Projects, attachments, CLI home and helper state. Transient helper sockets are excluded and recreated on restore; logs are excluded unless `--include-logs`. The CLIs' own argv[0] staging directory `cli-home/.codex/tmp/arg0` is excluded too: it holds symlinks to binaries inside the image and is recreated on the next CLI start. The rest of `cli-home` — login, configuration and session state — is archived, and a nested `tmp` or `logs` directory inside a project is archived. `manifest.json`'s `excluded_paths` records that path. |
| `host.tar.gz` | The certified host ledger, signing key and observation journal. |
| `manifest.json` | Digests, release and schema, and the recorded stop and database evidence. |

Check it immediately, and again before you rely on it:

```bash
sudo python3 "$INSTALL/tools/backup.py" verify --backup "$BACKUP"
```

`verify` recomputes digests and checks the internal consistency of the signed evidence and archive.
Its `evidence_assurance` value distinguishes guarded evidence from legacy unverified bundles. The
verification key is in the bundle, so this does **not** authenticate the bundle's external origin;
store it through a trusted channel. The tool does not print secrets. A failed backup may leave a
private `.incomplete-backup-*` directory for investigation; it is not a completed bundle.

To keep using the original deployment after a backup, start it and complete `recover` and recovery
registration as in [operations.md](operations.md). Store the bundle away from the host, mode 0700;
its authentication and host signing keys are sensitive.

## Upgrade

An upgrade goes **forward only**. A lower schema is not a smaller upgrade; it is a restore, because
the application cannot read a database written by a newer migration set and no code path migrates
down.

The same-schema case (a new image whose `expectedSchemaVersion` equals the running one) is the
rehearsed one: preflight and apply run against a real installation and the table, column, Flyway and
data checks below are compared before and after. A cross-schema step uses the identical procedure but
is not rehearsed end to end, so treat its extra migration as unreviewed.

The backup and stop certificate above are prerequisites. Keep the same stopped app, active hold,
database container and local Docker daemon from backup through migration. Other database clients
and host or container writers must be excluded from before the backup until migration finishes.
The checks compare the signed stop evidence and the live database's maintenance and schema state
with the backup; they do not compare every database row or prove that external writers were absent.

Supply the target release manifest and its SHA-256 through independently trusted channels. The
manifest contains `manifestVersion` (1), `releaseId`, full `sourceCommit`, `expectedSchemaVersion`,
`helperApiVersion` (2), and `appImageId` and `gatewayImageId` (full `sha256:` Docker image IDs).
The current Docker install package does not provide this manifest; its `release.json` is a different
format. Verify the manifest's publisher and image provenance separately: the supplied hash only
detects a mismatch and does not authenticate the publisher. Load both locally before preflight.
Cross-schema upgrade has not yet been rehearsed end to end; this is not a validated release procedure.

```bash
# The app has already been stopped by stop-and-certify; stop the gateway too.
docker compose stop gateway
sudo python3 "$INSTALL/tools/upgrade.py" preflight \
  --install-dir "$INSTALL" --host-root /srv/agentscommander-host \
  --release-manifest "$TARGET_RELEASE_MANIFEST" --manifest-sha256 "$TRUSTED_MANIFEST_SHA256" \
  --backup "$BACKUP"

# Apply independently repeats preflight and invokes migrate in the verified app image ID. It does
# not use the Compose file or permit manually supplied schema versions.
sudo python3 tools/upgrade.py apply --install-dir /srv/agentscommander \
  --host-root /srv/agentscommander-host --release-manifest "$TARGET_RELEASE_MANIFEST" \
  --manifest-sha256 "$TRUSTED_MANIFEST_SHA256" --backup "$BACKUP"

# Set AGENTSMASTER_IMAGE and AGENTSMASTER_GATEWAY_IMAGE in .env to the exact target image IDs
# from the manifest and AGENTSMASTER_SCHEMA_VERSION to its target schema before starting.
# Verify those settings independently: apply does not control subsequent Compose starts.
docker compose up -d
curl -fsS http://127.0.0.1:8080/internal/health/ready
# Complete recover and registration for the same OPERATION as in operations.md before resuming.
```

`preflight` refuses legacy unverified bundles, mismatched installation or stop evidence, changed
Docker/database identity, missing active maintenance state, an unavailable image, or a target schema
below the live and backed-up schema. It also requires that only the database is running in the
installation's Compose project. `apply` performs these checks again; the database lock is
released before migration so Flyway can modify its history. The operator's exclusion of outside
writers is essential during this interval. A post-migration check failure means the outcome is
uncertain; keep the application stopped and investigate before recovery.

The migration container has the Compose project label. If the Docker command times out or is
interrupted, it may still be running. Inspect the project's running containers and migration state
before any retry or restore; do not assume the timeout stopped the migration.

If `apply` fails, keep the business closed: diagnose, then either fix the migration or restore the
backup. The tool does not stop a separately started application or block arbitrary external writers.

## Restore

A restore is offline and two-phase, because the database has to be running before the dump can be
loaded but the target directory must be prepared without it.

Before removing the old installation, complete the backup and `stop-and-certify` steps above.
`prepare` needs root (or uid 10001) to restore protected files and their ownership. It restores
`config/` and `data/`, not the install package or `.env`. Use the matching install package and
configure `.env` with its image references and the database credentials in the restored private
`config/db.properties`; set `AGENTSMASTER_DB_USERNAME` and `AGENTSMASTER_DB_SCHEMA` to the restored
values, and `AGENTSMASTER_SCHEMA_VERSION` to the schema version recorded in the backup manifest.
The database name is not a separate setting: it is part of the `url` in `config/db.properties`, so
copy that file rather than retyping the URL — `AGENTSMASTER_DB_NAME` only names the database the
Compose `db` service creates. Keep `.env` private. Legacy bundles may need a separately retained stop
certificate and current host ledger, as their own operation ID is not verified stop evidence.

```bash
# From the old installation directory, after the old app was certified:
docker compose -p agentsmaster down
sudo python3 /srv/agentscommander/tools/restore.py prepare \
  --backup "$BACKUP" --target /srv/agentscommander-restored --old-project agentsmaster

# Set PACKAGE to the matching extracted install package retained from installation. The old install
# directory may be used if it remains present. Copy only package files; do not overwrite the restored
# config/ or data/ directories, and do not copy the old .env. This example uses the retained old
# installation as the source, and copies everything the package ships except the three directories
# the restore already produced: an explicit file list is easy to get wrong, and SHA256SUMS covers
# docker/ as well.
PACKAGE=/srv/agentscommander
sudo tar -C "$PACKAGE" -cf - --exclude=config --exclude=data --exclude=db --exclude=.env . \
  | sudo tar -C /srv/agentscommander-restored -xf -
(cd /srv/agentscommander-restored && sudo sha256sum --check --strict SHA256SUMS)
# Create a private .env in /srv/agentscommander-restored using the matching images and
# the database credentials in restored config/db.properties; do not expose its contents.
cd /srv/agentscommander-restored
sudo docker compose -p agentsmaster up -d db
# Wait for pg_isready to succeed before loading the dump.
sudo docker compose -p agentsmaster exec db pg_isready -U am_app -d agentsmaster
sudo python3 /srv/agentscommander/tools/restore.py finalize --target /srv/agentscommander-restored
```

`finalize` uses the database container **name, role and database recorded in the backup manifest**;
it has no override. The database just started must have that same container name, so reuse the
original Compose project name or arrange an equivalent name before finalizing. Do not point it at
the old database. The restored `.env` must have the matching PostgreSQL password and database
settings. A guarded bundle includes the host ledger and stop certificate created before backup.

`prepare` writes `restore-plan.json` with a new install operation and a fresh startup challenge, and
rewrites both `install.properties` and `install.marker` to match. `finalize` advances the deployment
epoch. `prepare` refuses when the target already holds an installation or restore plan, when the old
project still has running containers, when the backup fails verification, or when the configuration in
the backup does not match the manifest. The target must be absent or an entirely empty directory.

The installation's `restore_epoch` is deliberately **not** rotated. The gate accepts a recovery proof
only when the maintenance record, the proof, the certificate and the current installation all carry
the same epoch; the records inside a backup were written before the restore, so a rotated epoch would
make every one of them unusable and leave the restored deployment closed for good. What a restore
does rotate is the install operation, the deployment epoch and the startup challenge — and because the
consumption history comes back with the database, replaying a pre-restore proof still has to survive
the restored gate's own receipt check.

`finalize` restores the dump and points the deployment row at the new install operation. It does
**not** touch the generation or the trust state: the consumption history is immutable, and rolling
either back would re-open a state the gate has already closed.

What a restore deliberately does not do is re-register. The database snapshot already contains the
original ACTIVE hold. Do not open a new hold. Restore the host ledger and signing key into a new,
private directory, and use the evidence already in the restored config archive:

```bash
sudo python3 "$PACKAGE/tools/restore.py" restore-host --backup "$BACKUP" \
  --target /srv/agentscommander-restored-host --install-dir /srv/agentscommander-restored
sudo docker compose -p agentsmaster up -d
HOST="sudo python3 $PACKAGE/tools/host/host_maintenance.py --root /srv/agentscommander-restored-host"
EVIDENCE=/srv/agentscommander-restored/config/evidence
$HOST recover --container agentsmaster-app-1 --operation "$OPERATION" --evidence "$EVIDENCE"
# Set PROOF_DIGEST and GENERATION to the values printed by recover.
$HOST register --container agentsmaster-app-1 --evidence "$EVIDENCE" \
  --operation "$OPERATION" --proof "$PROOF_DIGEST" --generation "$GENERATION"
```

Check the recovery result and registration status, then resume the queue explicitly. If the matching
stop certificate or host ledger is missing, this procedure cannot establish the old environment's
death; do not substitute a fresh registration.

The backup restores the console credentials and stored sessions from backup time. Restore does not
rotate the credential generation, so an existing browser session may remain signed in if that
restored session is still valid. To check administrator access, sign out and sign back in with the
password and TOTP secret that were valid at backup time. The restored recovery codes also retain
their state from that backup.

## Back up and restore a format installation with separate database roles

For a registered format installation at the installed release schema, pass both
`--pg-bootstrap` and `--pg-installer` to `tools/backup.py create`. Bootstrap uses the
sealed installer role to take the backup locks. The runtime account reads the
database for the archive. The backup manifest records the role policy for restoration.

Use `tools/restore.py prepare` with the original external format ledger and a fresh
PostgreSQL target. Start only the target database and use `provision-restore` in
`tools/format_compose.py` with the matching role names and private credentials. Register
the target format configuration and use the format maintenance command `fence-restore`
before running `tools/restore.py finalize`. Finalization imports the database as the
temporary installer, resets that account, and opens runtime login after sealing
the restored permissions. Use the normal signed application permit and Host registration
before resuming the queue.

If finalization has already recorded its start marker, repeating it allows the
installer to be sealed again. To import an archive after that marker is recorded,
stop the first target and use the original backup and ledger to prepare an empty target.

## Refusals you will meet

| Refusal | Meaning |
| --- | --- |
| `a frozen maintenance operation id is required` | You tried to back up without freezing. Freeze first. |
| `the authentication key is missing` | `config/auth.key` is gone. A restore from this point could not decrypt any credential; find the file or restore from an older bundle. |
| `backup artifact digest changed` | The bundle was modified or corrupted. Do not use it. |
| `target already holds an installation` | Restore into an empty directory. Never over an existing one. |
| `the old environment is still running` | Stop every container of the old compose project first. |
| `forward-only: …; a downgrade is a restore` | Use `restore.py prepare` with a backup of the older schema. |
| `migration produced no success marker` | The stage ended without `MIGRATION_MIGRATE_OK`. The stage fails; a running application is **not** stopped for you, because `restart: "no"` means nothing restarts it and nothing kills it either. Treat the schema as unknown: stop the stack yourself before retrying. |
| `restore already started` | A prior or concurrent finalize attempt may have changed the new database. Do not repeat it there; stop it and prepare another empty target. |

## What has and has not been rehearsed

An earlier Linux rehearsal covered installation, registration and restore using the previous backup
sequence. It does not validate the new stop-before-backup guards or independent host-ledger restore;
those require a new end-to-end rehearsal.

Not yet rehearsed end to end: an upgrade across a real schema boundary on a copy of production data —
this branch has no image whose embedded migrations stop below the current head, so there is no honest
way to stage one. Until that run exists, treat `upgrade.py apply` as a reviewed tool, not as a proven
procedure — and keep the backup.
