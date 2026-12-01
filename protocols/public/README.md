# Public protocol test fixtures

Copyright 2026 cyPeng. The first-party examples in this directory are covered by
the repository's Apache-2.0 license. `manifest.json` is the exact public fixture
list; it records each file's bytes, SHA256 and first-party synthetic provenance.

Run from a repository or exported source root:

```sh
python protocols/verify_public.py --root .
python -m unittest discover -s protocols -p 'test_*.py'
```

The verifier uses Python's standard library, does not contact upstream services,
and rejects missing/unlisted fixtures, noncanonical or private paths, duplicate
JSON keys, non-finite numbers, symlinks/junctions, hash/length drift and unknown or
incomplete manifest metadata. The check establishes the reviewed file closure
and metadata integrity; it does not determine the legal status of arbitrary new
material or prove live-provider compatibility.

## Provenance and regression scope

All CodeBuddy examples were newly authored from the behavior needed by existing
adapter regressions, with fictitious session/request/message/tool/model IDs and
`/demo/workspace` paths. They are not redacted production recordings. Short
asserted text fragments (`PONG-p`, `CMDPROOF-command`, `D`) remain regression
sentinels. ACP method names, enum values, extension keys and option IDs preserve
the supported wire contract. Example authentication method labels are invented;
no authentication credential or user account is included.

The Codex and parity cases retain existing first-party synthetic contract
examples, with research-only metadata removed. They use fictitious IDs, example
text and fixed timestamps. No schema or SDK implementation was copied into this
public directory. Each manifest entry states its particular purpose.

| Public cases | Regression behavior |
| --- | --- |
| `codebuddy/acp-initialize.json` | Exact client handshake, load-session capability, opaque authentication method IDs |
| `codebuddy/acp-session-new.json` | New session, config notification, two fictitious models, mode/model/sandbox switches |
| `codebuddy/acp-session-prompt.json` | Public text, terminal success, repeated-frame identity |
| `codebuddy/acp-command.json` | Tool start, suppressed arguments/results, two ordered public chunks |
| `codebuddy/acp-tool-call.json` | Write start; suppress paths, bodies, status-less updates and checkpoint |
| `codebuddy/acp-permission-allow.json` | Offered option IDs, exact selected reply, single consumption |
| `codebuddy/acp-permission-reject.json` | Exact reject reply and permission-denied failure distinct from cancellation |
| `codebuddy/acp-cancel.json` | Notification-only cancel and cancelled prompt result |
| `codebuddy/acp-session-load.json` | Suppressed history replay, loaded model catalogue and follow-up turn |
| `codebuddy/acp-multiturn.json` | Two successful turns reuse a native session |
| `codebuddy/acp-container-auth-error.json` | Authentication-required error remains a transport failure |
| `codex/request-user-input.json` | Two-question canonical answer and exact nested wire response |
| `codex/public-stream.jsonl` | Reasoning/unknown suppression, answer and completion |
| `parity/acp-turn.json`, `parity/codex-turn.json` | Same ordered turn/text/tool/decision/completion arc across both drivers |
| `parity/expected-sequence.json` | Shared eight-signal contract, clean EOF and approval semantics |

Java tests consume only these 16 public fixtures. Existing frame order, full
client-frame equality, output allowlists, cancellation/denial distinction,
unknown-message suppression and terminal assertions remain in place. Example
model and client identity assertions use the new fictitious values. The examples
are regression inputs, not fresh CLI login or interoperability evidence.

## Upstream references and exclusion boundary

The manifest pins Codex CLI `0.162.1`, CodeBuddy CLI `2.164.0` and the ACP reference
SDK `1.4.0`, with official versioned release/source URLs. These are reference
metadata; they do not package or grant rights to those distributions. CodeBuddy
extensions are represented by the supported adapter contract; ACP alone does not
specify every vendor extension.

The private research trees (`protocols/codex`, `protocols/codebuddy`,
`protocols/dsh` and the original `protocols/parity`) are outside this public
closure. Their original manifests, hashes, copied SDK source, schema/types,
license snapshots and raw/production captures are retained privately. They are
not needed to run these Java regressions. No directory-wide redistribution
claim is made for that material. Any future inclusion needs its own exact-file,
exact-version provenance and applicable license/NOTICE review; a URL or this
project's license does not replace that review.
