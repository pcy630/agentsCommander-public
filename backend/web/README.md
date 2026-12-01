# Console authentication

`AgentWorkbenchApplication` requires an exact HTTPS origin (`agentsmaster.auth.origin`) and
`agentsmaster.auth.key-file`, an operator-owned 32-byte AES key outside the
application checkout and project containers. Linux key permissions must exclude
group and others. Keep the key with the control-plane service identity; changing
it without re-enrolling TOTP makes the existing seed unreadable.

There is no default administrator or public registration. After reviewed database
migrations, an operator runs `java -jar web-0.1.0-exec.jar --bootstrap-admin` from
an interactive server-local console with exactly three bootstrap options: `--actor <uuid>`,
`--key-file <path>` and `--db-config <path>`. The account is created in an empty
database; no legacy sessions/agents/workspace tuple is required or consulted.
Database credentials come only from the private four-key db-config file. Console
password and confirmation, and authenticator Base32 seed are read privately from
the terminal, never command arguments. Ten recovery codes are shown once on that
private console; only their hashes are stored, in the same transaction as the
account. The command does not migrate, provision, launch a runtime or perform
native login.

Running bootstrap against an existing singleton administrator fails atomically
and leaves the account and recovery codes unchanged. The command does not select
a fixture or create a second native namespace.

Authentication uses JDBC sessions, a rotated session and CSRF token at login,
Secure/HttpOnly/SameSite=Strict cookies, 30-minute inactivity and 8-hour absolute
expiry. Writes require the exact Origin and CSRF token. TOTP counters and recovery
consumption are serialized in PostgreSQL; rate limits persist failed attempts.
Logout, account disablement and persisted expiry revoke already-open event streams.

Web reads `/api/prompt-catalog` from PostgreSQL. Runner alone queries native Skills
and MCP metadata and publishes a bounded projection; unavailable/stale or mismatched
generations cannot become connected prompt candidates. The UI uses native default
model semantics while native model metadata is unavailable. Native credentials and
configuration are never part of these tables or HTTP responses.
