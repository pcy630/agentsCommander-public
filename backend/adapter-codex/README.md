# Pinned Codex adapter

Wire authority is the checked-in Codex0.162.1 schema and manifest under `protocols/codex`. Initialization sends `initialize`, waits for its response, then sends `initialized` before thread creation/resume. Thread requests always bind `/workspace` inside the registered production container. A turn receipt does not complete a task: only a matching `turn/completed` notification can normalize a terminal state, after Runner's durable acknowledgment.

`CodexAdapter` receives the same Supervisor instance for launch and I/O. It never launches fixtures or resolves host paths. Unknown notifications, stderr, internal reasoning, raw tool results and native error bodies are not published as public output. Native request IDs are represented by their canonical JSON encoding, preserving the distinction between numeric1 and string"1"; reply correlation consumes an exact request once. Request delivery is SENT, not acknowledgment of a resulting state change. Task7 owns persisted approval/user-input workflows and cancel execution.

On Java 21, blocking process streams can pin virtual-thread carriers. Each runtime therefore uses three dedicated daemon platform threads: one bounded stdin writer and independent stdout/stderr readers. This fixed thread count does not depend on host CPU count; protocol deadlines, queue limits and nonblocking router close remain unchanged.

`CodexInventory` reads native `skills/list` for `/workspace` and `mcpServerStatus/list` for the bound native thread, inside the same container and egress policy. It returns at most128skills/128servers/128tool names per server, with four32-server pages, truncation, bounded descriptions, actual enabled/auth/connection state, error presence, and observation time. It never publishes native exception text, HTTP endpoints, resources, tool schemas, environment/configuration or auth caches. A configured server name does not imply connectivity. Cache lifetime is30seconds; `skills/changed` invalidates it, and a concurrent refresh is marked stale. A stopped transport makes inventory unavailable.

The bounded result contains session, Agent, copy, state namespace, runtime and epoch identities. Runner owns the reader; Task8 must authorize requests and bridge persisted commands/results between Web and Runner JVMs. Web must not instantiate this adapter or access helper/stdin/stdout. Listing does not authorize MCP tool calls, OAuth, configuration writes/reloads or installs.

Native acceptance is opt-in and fails when prerequisites are absent:

```
AGENTSMASTER_CODEX_AGENT_ID=<registered-production-Agent> ./mvnw -pl backend/adapter-codex -am verify -Pcodex-native-acceptance '-Dit.test=CodexNativeIT#nativeInventory' -Dfailsafe.failIfNoSpecifiedTests=false
```

Run on the provisioned Linux host as the service account, with the console stopped so no second process shares the CLI's HOME. The authenticated model/shell test additionally requires `AGENTSMASTER_CODEX_AUTH_ACCEPTANCE=true` after the human completes the fixed maintenance login. It writes only `/workspace/.native-acceptance/result.txt`, observes a real successful native command item and completed turn, confirms stop, and resumes the persisted thread in a new runtime. Codex does not create a resumable rollout for an empty thread; no-auth thread creation therefore cannot prove resume. Provisioning, schema fixtures, CLI help/version and empty inventory do not establish authentication/model readiness. The host's installed toolchain supplies Codex, Node, rg and a shell; general Git/compiler/build-tool availability is not claimed.
