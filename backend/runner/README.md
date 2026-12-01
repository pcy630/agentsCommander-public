# Runner scheduling and execution

The execution core runs inside the single web console process,
`dev.agentsmaster.web.AgentWorkbenchApplication`. `WorkbenchConfiguration` wires the
queue, dispatcher, decision delivery, cleanup, capability discovery and recovery.
There is no separate runner daemon, container manager, admission spool or
lease/epoch scheduler in the current execution path. The packaged runner JAR is a
maintenance entry point for `--migrate` and `--import-archive` only.

## Shared project directories and conversation ordering

A project names its actual directory. Concurrent conversations use that same
directory, including the same uncommitted and ignored files; the workbench does
not create a worktree or workspace copy. Changes made by one conversation are
visible to the others. Native sessions remain owned by their conversation, and a
follow-up resumes only that conversation's saved reference.

The default `agentsmaster.runner.max-active-tasks` is **4** business runs globally.
Set it explicitly in the active **web** configuration to retain a lower cap, such
as `1`. Different conversations, even within one project, may run together. Each
conversation remains FIFO: its next run waits until its predecessor has both a
terminal ending and a confirmed process stop. An occupied conversation's queued
head does not prevent another conversation in the project from starting.

`JdbcRunQueue.claimNext(projectId, cap)` owns one short independent transaction:

1. Acquire the existing exclusive `task_run` table lock before any other query.
2. Count durable occupants globally and refuse when the configured cap is full.
3. Select the earliest queued run by project admission sequence whose conversation
   has no occupant, then atomically update it from QUEUED to RUNNING.

An occupant has `started_at is not null and (state <> 'ENDED' or stopped_at is null)`.
RUNNING, WAITING and STOPPING retain capacity; ENDED without `stopped_at` does too.
A handler returning, launch failing, or terminal event arriving does not by itself
release capacity. The table lock serializes competing claims and state writers;
claims inside an existing caller transaction are rejected to avoid lock inversion.
`RunCleanupService` retries unresolved endings and stops and releases capacity
only when the durable facts justify it. Runs are never automatically requeued or
resent after an uncertain native delivery.

## Capability probes

Prompt-free catalogue discovery has a separate global permit: at most **one
probe** runs at a time, independent of the business cap. A probe may run while
business conversations use the same project directory. It performs native
handshake and capability enumeration without a user prompt or task run.
Refreshes for an in-flight provider/project/model key merge into one observation.
A new conversation can observe capabilities and freeze its first accepted
message's execution settings while another conversation is active.

If a probe's process stop cannot be confirmed, its reconciliation retains the
probe permit until stop is proven. Business admission continues. A failed or stale
observation preserves the last successful catalogue. A read never starts a probe.

## Startup, shutdown and configuration

`DeploymentLock` enforces one console process per stable deployment directory.
Startup reads the previous runs' inventory and starts the queue paused. Only an
explicit queue resume admits work; recovery scans and new messages do not resume
it. Drain mode refuses resume and preserves cleanup/recovery behavior. Each run's
execution selection is frozen at message admission, so changes to project or
conversation defaults cannot alter an already queued turn. Stop and decision
operations address a run's own native driver and process group.

For installation and configuration of the container distribution, follow the
[Docker installation guide](../../docs/docker/install.md). See the
[operations guide](../../docs/docker/operations.md) for day-to-day operation.
Migrations remain an explicit maintenance step; the web application never
migrates at startup.

## Verification boundary

Queue integration tests use real PostgreSQL 18.6 in unique temporary schemas.
They exercise concurrent claims, conversation FIFO, durable occupancy, cap 4 and
explicit cap 1, plus state-writer races. Dispatch integration covers separate
native references, stop ownership, shared cwd, frozen settings, recovery and
drain behavior. Protocol and supervisor fixtures verify orchestration; they are
not evidence of real Codex/CodeBuddy CLI authentication, provider-side parallelism
or host process-tree isolation. Native acceptance must be run separately in its
prepared environment before making those claims.
