# Third-provider drill (T4.3)

This package is not a product feature. It is a **fixture** that answers one question with code instead of
an assertion in a document: *does adding a provider change the shared core?*

The answer must be no. A provider supplies exactly three things — a `ProviderDescriptor`, one
`LaunchSpec`, and a driver factory — plus a `Normalizer` for its own frames. Everything else (queue,
executor, decision delivery, run journal, event persistence) is written once and names no vendor.

| File | Role |
| --- | --- |
| `EchoProvider` | the seam: descriptor + argv + driver factory |
| `EchoNormalizer` | the vendor half: one frame in, one `AgentSignal` or one `Dropped` out |
| `EchoDriver` | the protocol state machine; `feed(frame)` stands in for "a frame arrived" |
| `EchoProviderContractTest` | the drill: seam, normalizer coverage, and the shared parity arc |

## Why this lives in `backend/runtime` and not `backend/adapter-api`

The card names `backend/adapter-api/src/test`, but `Provider` is declared in `backend/runtime` and
`runtime` depends on `adapter-api`, not the other way round. Putting the fixture in `adapter-api` would
require inverting that dependency (or duplicating the interface), which is precisely the kind of change
the drill exists to forbid. `adapter-api` still holds the `Normalizer`/`AgentSignal` contract the fixture
implements; the fixture package lives where the seam it implements is declared.

## What the fixture must never need

If a future provider change appears in any of these files, the drill has failed regardless of the tests:

- `runner/exec/TaskExecutor`, `runner/exec/NativeFrameQueue`, `runner/exec/EventBatchWriter`
- `runner/decision/DecisionService`, `persistence/DecisionRepository`
- `persistence/RunJournal`, `persistence/TaskRunRepository`, `persistence/JdbcEventWriter`
- `runner/queue/*` (the queue is per project, not per vendor)

Adding the third provider is a new package plus one line in the composition root that lists the installed
providers — nothing else.

## What is asserted

1. **Seam** — descriptor is complete, argv keeps every value as its own argument (a project directory with
   a space stays one argument), unset choices are not invented, resuming an unknown native session fails
   loudly instead of fabricating a continuation, and a turn submitted before a session is `REFUSED`.
2. **Normalizer** — every one of the eight `AgentSignalType` kinds is produced by a frame; a frame that is
   understood but is not public output (`reasoning`) is `Dropped(vendorUnknown=false)`; a frame the
   protocol does not know is `Dropped(vendorUnknown=true)`; neither is an output gap. A numeric native
   reference stays numeric (`0` is not `"0"`).
3. **Parity** — replaying the arc in `protocols/public/fixtures/parity/expected-sequence.json` through this driver yields
   exactly the sequence the two real drivers yield, with the ignored frames counted (2) rather than
   signalled, and the transport end reported as `Closed(CLEAN)`.
4. **Vocabulary stability** — `AgentSignalType.values()` order is asserted. Adding a ninth kind is a
   contract change that must update both drivers and the parity file first.

## Running it

```bash
./mvnw -pl backend/runtime -am test -Dtest=EchoProviderContractTest
```

## What it does not prove

The fixture proves the **reuse boundary**, not that a real CLI works. It never starts a process, never
speaks a real wire protocol and never authenticates. A real third provider still needs its own protocol
fixtures, its own handshake evidence and its own native acceptance run on a machine where the CLI is
installed and logged in.
