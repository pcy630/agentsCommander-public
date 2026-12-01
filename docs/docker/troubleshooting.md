# Troubleshooting

Every refusal carries a machine-readable reason; where it appears depends on who refused. Start with
the reason, not with the logs.

| Refused by | Where the reason is |
| --- | --- |
| A host tool (`tools/host`, `tools/backup.py`, `tools/restore.py`, `tools/upgrade.py`) | One JSON line on **stdout** (`"result":"REFUSED"`, `"reason":"..."`) and exit status 2. stderr is diagnostic text and is not the reason. |
| The application at startup or at a gate call | The last line of `docker compose logs app`, or the refusal code in the HTTP body. |
| The container control channel | The gate's own code. `CONTROL_NO_OUTPUT` is the exception: it carries the daemon's message, which is not a reason code. |

The examples use the default Compose project, container name, port and paths. For a custom installation,
use the consistent substitutions described in [install.md](install.md).

## First three commands

```bash
docker compose ps
curl -fsS http://127.0.0.1:8080/internal/health/ready ; echo
sudo python3 tools/host/host_maintenance.py --root /srv/agentscommander-host status --container agentsmaster-app-1
```

Between them they answer the three questions that matter: is anything running, may this deployment
serve traffic, and may it admit work.

## The console does not answer

| Symptom | Check |
| --- | --- |
| `curl: connection refused` | `docker compose ps`. If `gateway` is not up, `docker compose logs gateway`. Only the gateway publishes a port. |
| Gateway up, 502 from it | `docker compose logs app`: the app refused to start, and the reason is the last line of that log. A host tool's refusal, by contrast, is on the tool's own stdout. |
| `/internal/health/live` 200, `/ready` 503 `database_unavailable` | `docker compose ps db`, then `docker compose logs db`. The app never retries a broken database in a loop. |
| `/ready` 503 `schema_version_mismatch` | The database is not at the schema the image expects. Run the migrate stage, or use the image that matches the schema. Never ignore this one. |
| `/ready` 503 `storage_missing` / `storage_read_only` | `./data` is missing or not writable by uid 10001. `sudo chown -R 10001:10001 data`. |

## The application refuses to start

`docker compose logs app` ends with one of these. Each is a deliberate refusal, not a crash.

| Reason | What it means | What to do |
| --- | --- | --- |
| `INSTALL_CONFIG_MISSING` | `config/install.properties` is not mounted or not readable. | Check the `./config:/etc/agentsmaster:ro` mount and the file's mode (0600, owned by 10001 — the init stage hardens every file in `config/` to 0600 and every directory to 0700). Two later exceptions are expected and are not a problem: `install-trust` writes `config/trust-public.pem` at 0644 and widens `config/evidence` to 0755, because both hold public key material and the application reads them as uid 10001. |
| `INSTALL_MARKER_MISMATCH` | `install.marker` and `install.properties` disagree. | Someone edited one of them. Restore both from a backup; do not "fix" one side by hand. |
| `INSTALL_CONFIG_KEYS_INVALID` | The file has a missing or extra key. | It must contain exactly the 13 keys the installer writes. |
| `LIVE_IDENTITY_CREATE_REFUSED` | `data/live` is not writable, or `live.json` already exists. | The entrypoint removes the previous file on every ordinary start; if it cannot, the directory is wrong. Check ownership. |
| `CONTAINER_PID1_REQUIRED` | The JVM is not PID 1 | The image's entrypoint `execv`s the JVM. Running the jar under `docker run sh -c` breaks that and is unsupported. |
| `LIVE_IDENTITY_MISMATCH` | A control command ran in a different container than PID 1 | Control commands must `docker exec` into the running app container. The host tool does this for you. |
| `SCHEMA_RESOURCES_MISSING` | The jar has no migrations | Wrong image. |
| `CONTROL_UNAVAILABLE` | The gate could not read the database | Check `db` first. |
| `missing explicit installation state` | The `container_deployment` row was never written | Run the `install-record` stage (step 5 of [install.md](install.md)), then start the app as in step 6. Startup refuses the missing row; the packaged `restart: "no"` policy does not retry automatically. |
| `INSTALL_INIT_USAGE` (init stage, exit 2) | A value the init stage refuses, most often the database password | Its stdout names the offending value and the rule, for example the password charset `[A-Za-z0-9_-]{16,128}`. Nothing was written. |

## Setup and login

| Symptom | Meaning |
| --- | --- |
| Setup page says the console is already initialised | An administrator exists. Use the login page, or the recovery flow with a recovery code. |
| Login works, every task is refused | The installation is not registered, or the queue is paused. That is normal before registration and after recovery. Check `status`, then resume explicitly. |
| `--issue-setup-code` refuses | It needs an interactive terminal (`-it`) and refuses after an administrator exists. It also needs the running app container, so a stack whose app exited has nothing to attach to. Before first setup, rerunning the interactive command in [install.md](install.md#7-create-the-administrator) issues a fresh 15-minute code and invalidates earlier codes and unfinished setup sessions. |
| A setup code was already issued | The host tool records issuance and never stores the clear code, so `"state":"ALREADY_ISSUED"` reports the ledger entry — it does not prevent a replacement. Before an administrator exists, use the interactive application command above to replace a lost or expired code. After setup, use login or administrator recovery; recovery cannot create the first administrator. |

## Execution is blocked

`status` tells you which of these you are in:

| `registration_state` / `trust_state` | Meaning |
| --- | --- |
| `UNREGISTERED` / `UNBOUND` | Never registered. Run `keygen`, `install-trust`, `register`. |
| `PENDING` | The proposal was accepted but the matching commit was not. Run `register` again; it is idempotent. |
| `COMMITTED` / `PINNED` but tasks still refused | The queue is paused, a maintenance hold is active, or another registration still owns unresolved executions. Check `maintenance_state` and `docker compose logs app`. |
| `maintenance_state: ACTIVE` | A maintenance hold is frozen. Finish it: certify the stop, consume the proof, register using `--operation`, `--proof` and `--generation`. |
| `maintenance_state: PROOF_CONSUMED_AWAITING_REGISTRATION` | The proof was consumed. The only way forward is `register` with the same operation, proof and generation. |

## A stop request does not come back

Stop is not a bounded HTTP call. It waits at most five seconds for the run's executor to report, then
re-reads committed facts; the synchronous database calls on either side of that wait are unbounded.
The run may stay occupied and the request may hang until PostgreSQL or the network answers.

| Symptom | Check |
| --- | --- |
| `POST /api/runs/{id}/stop` hangs | `docker compose exec db psql -U am_app -d agentsmaster -c "select pid, state, wait_event_type, wait_event, left(query,80) from pg_stat_activity where state <> 'idle'"` |
| `wait_event_type = Lock` | Another session holds the row or table lock. Terminate that session only when you know what it is; the waiting write then completes and stays authoritative. |
| `ClientRead` on the app's own session | The call is waiting on the network. Only stopping the container ends it — use the maintenance flow in [operations.md](operations.md), never `docker kill`. |
| The run stays in a stopping state after the database recovers | Re-read `status`; the frozen set still owns it. Finish the maintenance hold; do not release the executor by hand. |

## Host tool refusals

| Reason | Meaning |
| --- | --- |
| `CONTAINER_NOT_FOUND` / `DOCKER_NEVER_STARTED` (created, never started) / `CONTAINER_NOT_RUNNING` (started, now stopped) | The three refusals `register` can give; registration needs the running container. `status` never returns them — see the note below the table. |
| `OLD_CONTAINER_NOT_FOUND` / `OLD_CONTAINER_NOT_RUNNING` | The same two facts on the `stop-and-certify` path, where the container the ledger names is gone or no longer running. Visible in the host tool's source; not exercised by a live stop-and-certify run. |
| `STOP_TARGET_UNKNOWN` / `STOP_TARGET_VANISHED` | The container is not there. Nothing can be certified; the gate will keep the executions occupied until you resolve it. |
| `STOP_TARGET_REPLACED` / `STOP_TARGET_RESTARTED` | The container id or its start time changed since registration. The old environment was not what you registered; do not sign anything. |
| `STOP_TARGET_WAS_NOT_RUNNING_BEFORE` | Something already stopped it. The exact-stop evidence cannot be produced after the fact; use a controlled fence path if you have one, otherwise re-register. |
| `CONTROL_REFUSED` + a reason | The gate refused. The reason is the gate's own code and is the authoritative answer. |
| `EVIDENCE_DIRECTORY_MISSING` | `--evidence` must point at the existing `config/evidence` directory. |
| `SIGNING_KEY_MISSING` | Run `keygen` first; the ledger and the key are created together. |
| `SETUP_CODE_ALREADY_ISSUED` | The host tool has already recorded its issuance instruction for this container. Reported as `"state":"ALREADY_ISSUED"` with `"result":"OK"` and exit 0, not as a refusal. |
| `CONTROL_NO_OUTPUT` | The control command produced no answer and the daemon's own message is attached. It is not a gate refusal code: read the attached text before concluding anything. |

If the gate refuses and the host tool has already published an envelope, that is fine: envelopes are
content-addressed and idempotent. Fix the cause and re-run the same command.

A container that was created but never started, and one that started and later stopped, are different
refusals: `status` reports neither (it answers `CONTROL_NO_OUTPUT exit=<code>` with the daemon's own
text) and the text does not distinguish them. Ask the engine for the fact the tool reads instead:

```bash
docker inspect --format '{{.State.StartedAt}}' <container>   # 0001-01-01T00:00:00Z means never started
```

`.State.Running` is `false` in both states and does not separate them. Do not use `register` itself as
a probe while diagnosing: it writes ledger entries and envelopes.

## Inspecting evidence

```bash
sudo python3 tools/host/host_maintenance.py --root /srv/agentscommander-host verify-ledger \
  --evidence /srv/agentscommander/config/evidence
```

This re-verifies every envelope in the evidence directory against the public key and re-checks every
digest in the host ledger. If it fails, the bytes changed: do not consume anything from that
directory.

## When you want to start over

A reinstall cannot recover credentials encrypted with a lost authentication key. Restore the
matching configuration, data and database together from a backup in an empty directory, following
[backup-restore.md](backup-restore.md); the restore deliberately keeps the installation's
`restore_epoch`. Keep the old installation's directories until the restored instance is verified.

If an existing `db/` holds an earlier installation while the current `config/` carries different
credentials or identities, nothing in these stages resets it. Changed database credentials can fail
connection authentication. When the connection succeeds, `install-record` compares the identity it
was given against the row already stored: a compatible identity makes it a no-op, an incompatible one
is refused with `installation identity mismatch`, and with no row present the guard refuses nonfresh
data with `existing product data or gate history prevents initialization`. Preserve both directories
and recover the matching configuration or restore a matching backup. Do not mix a new configuration
with an old database.

The packaged stack stores state in bind-mounted `./config`, `./data` and `./db` directories.
`docker compose down -v` removes containers and any anonymous volume the engine created for an
image-declared mount point those binds do not cover — the PostgreSQL image declares
`/var/lib/postgresql` while `./db` covers only its data subdirectory, so such a volume can exist and
holds none of the database's contents — but it **does not erase these host directories** and cannot
reset this installation. If you deliberately abandon the old installation, keep its state separate
and use a new empty directory and a distinct Compose project for the new installation; the install
steps do not delete the old data for you.

## Where the logs are

| What | Where |
| --- | --- |
| Container stdout/stderr | `docker compose logs app`, `docker compose logs gateway`, `docker compose logs db` |
| Application logs | `docker compose logs app`. The service writes to stdout; `data/logs` belongs to the data layout and holds run artifacts, not the service log. |
| Host tool history | `/srv/agentscommander-host/journal.jsonl` (append-only, one line per step) |
| Gate receipts | `host_maintenance.py status` and the `container_proof_consumption` table |
