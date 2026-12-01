# Operating a Docker installation

Everything here is a host command. Run the host tool with `sudo` so it can access the uid 10001
configuration and evidence directories. Nothing is run inside the application container except the
console itself and the two production entry points the image already defines.

Commands below use the default project, container name, port and paths. For a custom installation,
apply the consistent project, container, port, origin and path substitutions in [install.md](install.md).

## Day-to-day commands

| Task | Command |
| --- | --- |
| Start | `docker compose up -d` |
| Stop (keeps state) | `docker compose down` |
| Stop and keep the database running | `docker compose stop app gateway` |
| Logs | `docker compose logs -f app` |
| Process list | `docker compose ps` |
| Liveness | `curl -fsS http://127.0.0.1:8080/internal/health/live` |
| Readiness | `curl -fsS http://127.0.0.1:8080/internal/health/ready` |
| Gate status | `sudo python3 tools/host/host_maintenance.py --root /srv/agentscommander-host status --container agentsmaster-app-1` |

`docker compose down` removes containers; the installation state remains in the bind-mounted
`./config`, `./data` and `./db` directories. Adding `-v` also removes the anonymous volumes the
engine created for image-declared mount points that a bind mount here does not cover — the
PostgreSQL image declares `/var/lib/postgresql` while `./db` covers only its data subdirectory —
and those volumes hold none of this installation's state: the database bytes are in `./db`, which
`-v` never touches. The stack declares no named volumes, and `down -v` is not an installation reset.

## Restarting is not free

`restart: "no"` is on purpose. A restart gives the application a new incarnation, and the gate
refuses a fresh registration while an older committed registration still owns unresolved executions —
so a plain `register` after a restart is refused on purpose. The old environment has to be proved
dead first.

Which proof you need depends on what the container did:

| What happened | Proof | Command |
| --- | --- | --- |
| You are replacing it, and it is still running | exact stop you observed yourself | `stop-and-certify --mode stop` |
| Its PID 1 died and it came back under the same id | same-id fence, container stopped now | `stop-and-certify --mode fence` |
| It came back and is running again | same-id fence with the new incarnation | `stop-and-certify --mode fence --live-identity data/live/live.json` |

After the certificate, the flow is the same as any maintenance: `recover`, then
a recovery registration with `register --operation ... --proof ... --generation ...`, then resume
the queue explicitly. See "Stopping a deployment on purpose"
below for the full sequence.

A container that has never been restarted cannot be fenced (`FENCE_HAS_NO_RESTART`). Let it restart
once — `docker start` is enough — and the fence path opens.

Running tasks do **not** survive any of this. A task that was running is recorded as uncertain and
stays occupied until the maintenance flow resolves it — that is exactly what the frozen set is for.

## Health: live versus ready

* `/internal/health/live` answers as long as the JVM serves HTTP. A database outage never makes it
  fail, so an orchestrator cannot turn a database problem into a restart loop.
* `/internal/health/ready` adds the database connection, the schema version the startup gate
  accepted, and the writability of the directories the product writes into. Every failure is `503`
  with one code: `database_unavailable`, `schema_missing`, `schema_unavailable`,
  `schema_version_mismatch`, `storage_missing`, `storage_read_only`, `probe_failed`.

Two facts are reported and never affect the status code: `registered` (execution registration) and
`cliConfigured` (whether any agent CLI keeps state in the mounted CLI home). Setup and login stay
available while unregistered or unlogged-in; only execution is blocked.

## Stopping a deployment on purpose

A plain stop is enough when nothing is running. When tasks are running, or when you are about to
replace the installation, use the maintenance flow so the gate keeps ownership of every unresolved
execution:

```bash
HOST="sudo python3 tools/host/host_maintenance.py --root /srv/agentscommander-host"
EVIDENCE=/srv/agentscommander/config/evidence
OPERATION=$(openssl rand -hex 32)

# 1. Freeze the exact unresolved set of the currently committed registration.
$HOST maint-begin --container agentsmaster-app-1 --operation "$OPERATION"

# 2. Stop the exact old container and sign the death certificate.
$HOST stop-and-certify --mode stop --container agentsmaster-app-1 --operation "$OPERATION" --evidence "$EVIDENCE"

# 3. Start the replacement; it creates a new incarnation.
docker compose up -d app

# 4. Sign the recovery proof and let the gate consume it.
$HOST recover --container agentsmaster-app-1 --operation "$OPERATION" --evidence "$EVIDENCE"

# 5. Set PROOF_DIGEST and GENERATION to proof_digest and generation from step 4,
#    then complete the hold with a RECOVERY registration.
$HOST register --container agentsmaster-app-1 --evidence "$EVIDENCE" \
  --operation "$OPERATION" \
  --proof "$PROOF_DIGEST" --generation "$GENERATION"
```

After step 5 the hold is `COMPLETED`, the registration is `COMMITTED`, and the queue is still
**paused**. Resume it when you mean it.

What each step refuses to do, and why:

* `maint-begin` refuses to start when another maintenance hold is active, or when the registration
  you named was never committed.
* `stop-and-certify` only signs a stop it observed itself: same container id, same start timestamp,
  running before, not running after. A container that vanished, was replaced, or was already stopped
  is `unknown`, never "stopped".
* `recover` refuses without a certificate, and the gate refuses a proof whose frozen set, target
  epoch, challenge or incarnation does not match exactly.
* A recovery registration refuses unless the hold is exactly `PROOF_CONSUMED_AWAITING_REGISTRATION`
  with the same operation and generation.

An empty frozen set is not a wildcard. It means "this registration had nothing unresolved", and it
still requires a signed stop.

## Known limit: database calls are synchronous and unbounded

Every run-lifecycle read and write is a synchronous JDBC call. Nothing in this distribution bounds
how long one of them may take: acquiring a pooled connection, reading from an established
connection, waiting on a row lock or on a migration lock can all block until the server, the network
or the operator resolves it.

What that means in practice:

* A stop request bounds **only** the wait for the run's executor to report — five seconds — and then
  re-reads the committed facts. It does not bound the database or supervisor calls on either side of
  that wait, so `POST /api/runs/{id}/stop` is not guaranteed to return within any fixed time.
* A blocked terminal write keeps the run's executor slot occupied, so project capacity is not
  released until the call returns. Restarting does not shorten this: the maintenance flow still has
  to resolve the frozen set.
* A blocked write that later completes is still the authority. Do not release the executor or start
  a second writer while the first call may still be in flight; a caller-side timeout is not a
  rollback and must not be treated as one.

Look at the database before restarting anything:

```bash
docker compose exec db psql -U am_app -d agentsmaster \
  -c "select pid, state, wait_event_type, wait_event, left(query, 80) \
      from pg_stat_activity where state <> 'idle'"
```

`wait_event_type = 'Lock'` means another session holds the lock; terminate that session
deliberately (`select pg_terminate_backend(<pid>)`) only when you know what it is. `ClientRead` on
the application's own session with a query still open means the call is waiting on the network, and
only stopping the container ends it — with the maintenance flow below, not with `docker kill`.

## Containers, volumes and what is where

| Path | Contents | Writable by |
| --- | --- | --- |
| `./config` | `install.properties`, `install.marker`, `db.properties`, `auth.key`, `trust-public.pem`, `evidence/` | init stage only; mounted read-only into `app` |
| `./data` | `projects/`, `attachments/`, `logs/`, `cli-home/`, `helper-state/`, `helper-sockets/`, `live/` | `app` (uid 10001) |
| `./db` | PostgreSQL data directory | `db` container only |
| `/srv/agentscommander-host` | ledger, signing key, observation journal | the operator; **no container mounts it** |

The signing key is the one thing that must never enter a container, a project directory or a CLI
home. If it does, treat the installation as compromised and re-key before the next registration.

## Agent CLI state

The agent CLIs (`codex`, `codebuddy`) are installed in the image at fixed versions and keep their
login state under `data/cli-home`. Logging them in is the operator's job and is done from the
console, not from this document. On a fresh installation `cliConfigured` is `false`; that is a
configuration state, not a failure, and it does not block setup or login.

## What to watch

* `docker compose logs app | grep -i refused` — every refusal is one precise machine-readable line.
* `... status` — the gate snapshot: `trust_state`, `registration_state`, `maintenance_state`,
  `deployment_epoch`, `generation`.
* `... verify-ledger --evidence ./config/evidence` — re-verifies every published envelope offline.
  Run it after any file-level restore or a suspicious copy.
